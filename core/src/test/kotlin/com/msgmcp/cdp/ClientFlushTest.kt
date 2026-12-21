package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClientFlushTest {
    private fun granted(h: Harness = Harness()): Pair<Harness, MsgmcpCdp> {
        val client = h.client()
        client.setConsent(true)
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        h.transport.requests.clear()
        return h to client
    }

    @Test
    fun `request shape matches the client batch contract`() {
        val (h, client) = granted()
        client.track("cart.add", mapOf("sku" to "A-1", "qty" to 2))
        client.flush()
        h.scheduler.runDue()
        val request = h.transport.requests.single()
        assertEquals("https://ingest.test/v1/client/batch?k=$TEST_KEY", request.url)
        assertEquals("application/json", request.headers["Content-Type"])
        assertEquals("com.example.app", request.headers["Msgmcp-App-Id"])
        val body = JsonValue.parse(request.body) as JsonValue.Obj
        assertEquals(listOf("batch", "sent_at"), body.fields.keys.toList())
        assertEquals(Timestamps.format(h.scheduler.now), body.string("sent_at"))
        val item = (body["batch"] as JsonValue.Arr).items.single() as JsonValue.Obj
        assertNull(ItemValidator.validate(item, ItemValidator.Mode.CLIENT, hasIdentityToken = false))
        assertEquals(client.currentAnonymousId, item.string("anonymous_id"))
        assertEquals("""{"sku":"A-1","qty":2}""", item["properties"]!!.encode())
        val expectedContext = """{"library":{"name":"msgmcp-android","version":"${MsgmcpCdp.LIBRARY_VERSION}"},""" +
            """"app":{"id":"com.example.app","version":"1.2.3"},"os":{"name":"Android","version":"14"},""" +
            """"locale":"ko-KR","timezone":"Asia/Seoul"}"""
        assertEquals(expectedContext, item["context"]!!.encode())
    }

    @Test
    fun `flushes on the interval and at twenty queued items`() {
        val (h, client) = granted()
        repeat(19) { client.track("e") }
        h.scheduler.runDue()
        assertTrue(h.transport.requests.isEmpty())
        client.track("e")
        h.scheduler.runDue()
        assertEquals(20, h.transport.items().size)
        client.track("e")
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS - 1)
        assertEquals(1, h.transport.requests.size)
        h.scheduler.advance(1)
        assertEquals(2, h.transport.requests.size)
    }

    @Test
    fun `splits large queues into contract-sized batches`() {
        val (h, client) = granted()
        val filler = "x".repeat(1000)
        repeat(150) { client.track("bulk", mapOf("p" to filler)) }
        h.scheduler.runDue()
        val bodies = h.transport.requests.map { it.body.toByteArray().size }
        assertTrue(bodies.all { it <= Limits.CLIENT_BATCH_MAX_BYTES }, "$bodies")
        assertTrue(h.transport.bodies().all { (it["batch"] as JsonValue.Arr).items.size <= Limits.CLIENT_BATCH_MAX_ITEMS })
        assertEquals(150, h.transport.items().size)
    }

    @Test
    fun `user_id travels only with a sendable token for the same subject`() {
        val (h, client) = granted()
        val token = testToken("u1", h.nowSeconds() + 120)
        client.identify("u1", token, mapOf("plan" to "pro"))
        client.track("while.valid")
        client.flush()
        h.scheduler.runDue()
        val first = h.transport.bodies().single()
        assertEquals(token, first.string("identity_token"))
        assertTrue(h.transport.items().all { it.string("user_id") == "u1" })

        client.track("near.expiry")
        // Jump past the 30 s margin before the periodic flush gets a chance to run.
        h.scheduler.now += 95_000
        h.scheduler.runDue()
        val second = h.transport.bodies().last()
        assertFalse(second.has("identity_token"))
        val item = (second["batch"] as JsonValue.Arr).items.single() as JsonValue.Obj
        assertFalse(item.has("user_id"))
        assertTrue(Limits.ANONYMOUS_ID.matches(item.string("anonymous_id")!!))
    }

    @Test
    fun `401 identity_token_invalid forgets the token and re-queues stripped items once`() {
        val h = Harness()
        val (_, client) = granted(h)
        client.identify("u1", testToken("u1", h.nowSeconds() + 3600), mapOf("plan" to "pro"))
        h.transport.respond(401, """{"error":{"code":"identity_token_invalid","message":"bad"}}""")
        client.flush()
        h.scheduler.runDue()
        assertEquals(2, h.transport.requests.size)
        assertNull(h.tokenStore.load())
        val retried = (h.transport.bodies()[1]["batch"] as JsonValue.Arr).items.single() as JsonValue.Obj
        assertFalse(retried.has("user_id") || retried.has("traits"))
        assertFalse(h.transport.bodies()[1].has("identity_token"))
        assertTrue(h.callbacks.errors.any { it.code == "identity_token_invalid" })
    }

    @Test
    fun `items the server would reject too_old are dropped locally`() {
        val (h, client) = granted()
        client.track("stale")
        h.transport.failNetwork()
        client.flush()
        h.scheduler.runDue()
        h.scheduler.now += Limits.PAST_WINDOW_MS + 1
        client.track("fresh")
        h.scheduler.advance(Limits.BACKOFF_MAX_MS)
        assertEquals(listOf("fresh"), h.transport.bodies().last().let { b -> (b["batch"] as JsonValue.Arr).items.map { (it as JsonValue.Obj).string("event") } })
        assertTrue(h.callbacks.errors.any { it.code == "too_old" })
    }

    @Test
    fun `retryable failures back off and keep the batch, others drop it`() {
        val (h, client) = granted()
        client.track("keep")
        h.transport.respond(503)
        h.transport.respond(429, retryAfter = "9")
        client.flush()
        h.scheduler.runDue()
        assertEquals(1, h.transport.requests.size)
        h.scheduler.advance(749)
        assertEquals(1, h.transport.requests.size)
        h.scheduler.advance(1) // attempt 0 with random 0.5: 500 + 250 ms
        assertEquals(2, h.transport.requests.size)
        h.scheduler.advance(8_999)
        assertEquals(2, h.transport.requests.size)
        h.scheduler.advance(1) // Retry-After 9 s outranks the 1.5 s backoff
        assertEquals(3, h.transport.requests.size)
        assertTrue(h.transport.bodies().all { (it["batch"] as JsonValue.Arr).items.size == 1 })

        client.track("bad")
        h.transport.respond(400, """{"error":{"code":"validation_failed","message":"x"}}""")
        client.flush()
        h.scheduler.runDue()
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        assertEquals(4, h.transport.requests.size)
        assertTrue(h.callbacks.errors.any { it.code == "validation_failed" })
    }

    @Test
    fun `server item rejections are reported`() {
        val (h, client) = granted()
        client.track("x")
        h.transport.respond(200, """{"accepted":0,"duplicate":0,"rejected":[{"index":0,"code":"event_name_blocked"}]}""")
        client.flush()
        h.scheduler.runDue()
        assertEquals("event_name_blocked", h.callbacks.errors.single().code)
    }

    @Test
    fun `privacy boundary during first request stops later batches`() {
        for (boundary in listOf("none", "withdrawal", "reset", "regrant")) {
            val (h, client) = granted()
            repeat(131) { client.track("prior") }
            h.transport.script.addLast {
                when (boundary) {
                    "withdrawal" -> client.setConsent(false)
                    "reset" -> client.reset()
                    "regrant" -> {
                        client.setConsent(false)
                        client.setConsent(true)
                    }
                }
                HttpResponse(200, FakeTransport.OK_BODY)
            }
            h.scheduler.runDue()
            val prior = if (boundary == "none") 131 else 100
            assertEquals(prior, h.transport.items().count { it.string("event") == "prior" }, boundary)
            if (boundary == "withdrawal") client.setConsent(true)
            client.track("fresh")
            client.flush()
            h.scheduler.runDue()
            assertEquals(prior, h.transport.items().count { it.string("event") == "prior" }, boundary)
            assertEquals("fresh", h.transport.items().last().string("event"))
        }
    }

    @Test
    fun `stale retry response must not delay the new identity`() {
        val (h, client) = granted()
        client.track("prior")
        h.transport.script.addLast {
            client.reset()
            client.track("fresh")
            HttpResponse(429, "{}", "60")
        }
        client.flush()
        h.scheduler.runDue()
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        assertEquals(listOf("prior", "fresh"), h.transport.items().map { it.string("event") })
    }
}
