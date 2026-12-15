package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RejectionTest {
    private class DebugCallbacks : MsgmcpCallbacks {
        val errors = ArrayList<MsgmcpError>()
        val debug = ArrayList<String>()
        override fun onError(error: MsgmcpError) { errors.add(error) }
        override fun onDebug(message: String) { debug.add(message) }
    }

    private fun body(vararg codes: String) = codes.withIndex()
        .joinToString(",", """{"accepted":0,"duplicate":0,"rejected":[""", "]}") { """{"index":${it.index},"code":"${it.value}"}""" }

    private fun setup(callbacks: DebugCallbacks): Pair<Harness, MsgmcpCdp> {
        val h = Harness()
        val client = MsgmcpCdp(
            MsgmcpConfig(
                publishableKey = TEST_KEY, baseUrl = "https://ingest.test/", device = DeviceContext(appId = "com.example.app"),
                transport = h.transport, scheduler = h.scheduler, clock = h.scheduler, callbacks = callbacks,
                backoff = BackoffPolicy { 0.0 },
            ),
        )
        client.setConsent(true)
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        h.transport.requests.clear()
        return h to client
    }

    @Test
    fun `quiet rejections are dropped without retry and reported once per code`() {
        val callbacks = DebugCallbacks()
        val (h, client) = setup(callbacks)
        val quiet = listOf("event_name_unregistered", "invalid_event_id", "dropped_consent", "too_old")
        h.transport.respond(200, body(*quiet.toTypedArray(), "dropped_consent"))
        h.transport.respond(200, body("dropped_consent"))
        repeat(5) { client.track("page.view") }
        client.flush()
        h.scheduler.runDue()
        client.track("page.view")
        client.flush()
        h.scheduler.runDue()
        h.scheduler.advance(Limits.BACKOFF_MAX_MS)
        assertEquals(2, h.transport.requests.size)
        assertEquals(emptyList<MsgmcpError>(), callbacks.errors)
        assertEquals(quiet.size, callbacks.debug.size)
        quiet.forEachIndexed { i, code -> assertTrue(callbacks.debug[i].contains(code), callbacks.debug[i]) }
    }

    @Test
    fun `other rejections still reach onError`() {
        val callbacks = DebugCallbacks()
        val (h, client) = setup(callbacks)
        h.transport.respond(200, body("dropped_consent", "event_id_conflict"))
        client.track("a")
        client.track("b")
        client.flush()
        h.scheduler.runDue()
        assertEquals(listOf("event_id_conflict"), callbacks.errors.map { it.code })
    }

    @Test
    fun `crm_quota_exceeded backs off while 4xx other than 429 drops`() {
        val callbacks = DebugCallbacks()
        val (h, client) = setup(callbacks)
        h.transport.respond(429, """{"error":{"code":"crm_quota_exceeded","message":"x"}}""")
        h.transport.respond(403, """{"error":{"code":"origin_not_allowed","message":"x"}}""")
        client.track("a")
        client.flush()
        h.scheduler.runDue()
        assertEquals(1, h.transport.requests.size)
        h.scheduler.advance(500)
        assertEquals(2, h.transport.requests.size)
        h.scheduler.advance(Limits.BACKOFF_MAX_MS)
        assertEquals(2, h.transport.requests.size)
        assertEquals(listOf("origin_not_allowed"), callbacks.errors.map { it.code })
    }

    @Test
    fun `generated event ids are lowercase UUIDv4`() {
        val callbacks = DebugCallbacks()
        val (h, client) = setup(callbacks)
        client.track("a")
        client.flush()
        h.scheduler.runDue()
        assertTrue(h.transport.items().all { Limits.ANONYMOUS_ID.matches(it.string("event_id")!!) })
    }
}
