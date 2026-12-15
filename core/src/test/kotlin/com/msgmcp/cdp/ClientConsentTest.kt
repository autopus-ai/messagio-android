package com.msgmcp.cdp

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ClientConsentTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `pending consent keeps items in memory and sends nothing`() {
        val file = File(dir, "q.jsonl")
        val h = Harness(queueStore = FileQueueStore(file))
        val client = h.client()
        assertEquals(MsgmcpCdp.Consent.PENDING, client.consentState)
        repeat(25) { client.track("page.view") }
        h.scheduler.advance(60_000)
        assertTrue(h.transport.requests.isEmpty())
        assertTrue(!file.exists() || file.readText().isEmpty())
        assertNull(h.keyValueStore.get(MsgmcpCdp.KEY_ANONYMOUS_ID))
        assertNull(h.keyValueStore.get(MsgmcpCdp.KEY_CONSENT))
    }

    @Test
    fun `grant persists the buffered queue and starts sending`() {
        val file = File(dir, "q.jsonl")
        val h = Harness(queueStore = FileQueueStore(file))
        val client = h.client()
        client.track("signup")
        client.setConsent(true)
        assertEquals("granted", h.keyValueStore.get(MsgmcpCdp.KEY_CONSENT))
        assertEquals(client.currentAnonymousId, h.keyValueStore.get(MsgmcpCdp.KEY_ANONYMOUS_ID))
        assertEquals(2, file.readLines().size)
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        val items = h.transport.items()
        assertEquals(listOf("track", "identify"), items.map { it.string("type") })
        assertEquals(JsonValue.obj("analytics" to JsonValue.Str("GRANTED")), items[1]["consent"])
        assertTrue(FileQueueStore(file).load().isEmpty())
    }

    @Test
    fun `deny clears the queue, forgets the token and blocks later events`() {
        val file = File(dir, "q.jsonl")
        val h = Harness(queueStore = FileQueueStore(file))
        val client = h.client()
        client.setConsent(true)
        client.identify("u1", testToken("u1", h.nowSeconds() + 3600))
        client.track("signup")
        client.setConsent(false)
        client.track("after.deny")
        h.scheduler.advance(60_000)
        assertTrue(h.transport.requests.isEmpty())
        assertTrue(FileQueueStore(file).load().isEmpty())
        assertNull(h.tokenStore.load())
        assertEquals("denied", h.keyValueStore.get(MsgmcpCdp.KEY_CONSENT))
        assertNull(h.keyValueStore.get(MsgmcpCdp.KEY_ANONYMOUS_ID))
    }

    @Test
    fun `a stored grant resumes the persisted queue on the next launch`() {
        val file = File(dir, "q.jsonl")
        val kv = InMemoryKeyValueStore()
        val first = Harness(queueStore = FileQueueStore(file), keyValueStore = kv)
        val client = first.client()
        client.setConsent(true)
        client.track("before.restart")
        val anonymousId = client.currentAnonymousId

        val second = Harness(queueStore = FileQueueStore(file), keyValueStore = kv)
        val restarted = second.client()
        assertEquals(MsgmcpCdp.Consent.GRANTED, restarted.consentState)
        assertEquals(anonymousId, restarted.currentAnonymousId)
        second.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        assertEquals(listOf("identify", "before.restart"), second.transport.items().map { it.string("event") ?: "identify" })
    }

    @Test
    fun `anonymous ids are lowercase UUIDv4 and reset rotates them`() {
        val h = Harness()
        val client = h.client()
        client.setConsent(true)
        val before = client.currentAnonymousId
        assertTrue(Limits.ANONYMOUS_ID.matches(before))
        client.identify("u1", testToken("u1", h.nowSeconds() + 3600))
        client.reset()
        assertNotEquals(before, client.currentAnonymousId)
        assertTrue(Limits.ANONYMOUS_ID.matches(client.currentAnonymousId))
        assertNull(h.tokenStore.load())
        assertEquals(client.currentAnonymousId, h.keyValueStore.get(MsgmcpCdp.KEY_ANONYMOUS_ID))
    }

    @Test
    fun `invalid input is dropped with an error and PII hints only warn`() {
        val h = Harness()
        val client = h.client()
        client.setConsent(true)
        client.track("Bad Name")
        client.track("ok", mapOf("deep" to mapOf("deeper" to mapOf("x" to 1))))
        client.track("ok", mapOf("obj" to Any()))
        client.track("user_email.sent", mapOf("phone" to "redacted", "nested" to mapOf("card_last4" to "1234")))
        assertEquals(listOf("invalid_event_name", "properties_invalid", "properties_invalid"), h.callbacks.errors.map { it.code })
        assertEquals(3, h.callbacks.warnings.size)
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS)
        assertEquals(listOf(null, "user_email.sent"), h.transport.items().map { it.string("event") })
    }

    @Test
    fun `identify refuses tokens for another user or already expired`() {
        val h = Harness()
        val client = h.client()
        client.setConsent(true)
        client.identify("u1", testToken("u2", h.nowSeconds() + 3600))
        client.identify("u1", testToken("u1", h.nowSeconds() + 30))
        client.identify("u1", "not-a-token")
        assertEquals(
            listOf("identity_token_subject_mismatch", "identity_token_expired", "identity_token_malformed"),
            h.callbacks.errors.map { it.code },
        )
        assertNull(h.tokenStore.load())
    }
}
