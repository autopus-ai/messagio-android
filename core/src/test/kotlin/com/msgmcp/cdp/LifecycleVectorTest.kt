package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Runs the vendored delivery-outcome and reset vectors against the whole client, so the answer
 * parsing, the retry rule and the persisted queue are covered together.
 */
class LifecycleVectorTest {
    private fun JsonValue.Obj.str(key: String) = (this[key] as? JsonValue.Str)?.value
    private fun JsonValue.Obj.bool(key: String) = this[key] == JsonValue.Bool(true)
    private fun JsonValue.Obj.int(key: String) = (this[key] as JsonValue.Num).value.toInt()

    private fun grantedHarness(granted: Boolean): Harness {
        val h = Harness()
        if (granted) h.keyValueStore.put(MsgmcpCdp.KEY_CONSENT, "granted")
        return h
    }

    @Test
    fun `delivery-outcome vectors`() {
        for (c in Vectors.cases(Vectors.load("delivery-outcome"))) {
            val name = c.str("name")
            val h = grantedHarness(true)
            if (c.bool("network_error")) {
                h.transport.failNetwork()
            } else {
                val body = c["body"]?.takeIf { it != JsonValue.Null }?.encode() ?: ""
                h.transport.respond(c.int("status"), body, c.str("retry_after"))
            }
            val client = h.client()
            client.track("signup")
            client.flush()
            h.scheduler.runDue()
            val outcome = c.str("outcome")
            assertEquals(1, h.transport.requests.size, name)
            assertEquals(if (outcome == "retry") 1 else 0, client.queuedCount, "$name: queued")
            val dropped = h.callbacks.errors.any { it.message.startsWith("batch dropped") }
            assertEquals(outcome == "drop", dropped, "$name: dropped")
            // A retry waits for its backoff; a final answer leaves nothing to send again.
            h.scheduler.advance(Limits.BACKOFF_MAX_MS)
            assertEquals(if (outcome == "retry") 2 else 1, h.transport.requests.size, "$name: requests")
        }
    }

    @Test
    fun `reset vectors`() {
        for (c in Vectors.cases(Vectors.load("reset"))) {
            val name = c.str("name")
            val expected = c["expected"] as JsonValue.Obj
            val h = grantedHarness(c.str("consent") == "granted")
            repeat(64) { h.transport.respond(503) }
            val client = h.client()
            if (c.bool("identified")) client.identify("user-1", testToken("user-1", h.nowSeconds() + 3600))
            repeat(c.int("queued_before")) { client.track("page.view") }
            val before = client.currentAnonymousId
            client.reset()
            repeat(c.int("track_after_reset")) { client.track("page.view") }
            assertEquals(expected.int("queued_after_reset"), client.queuedCount, "$name: queued_after_reset")
            assertEquals(expected.bool("anonymous_id_rotated"), client.currentAnonymousId != before, name)
            assertEquals(expected.bool("identity_token_kept"), h.tokenStore.load() != null, name)
            assertEquals(expected.str("consent_after_reset"), client.consentState.name.lowercase(), name)
            val restarted = MsgmcpCdp(h.config())
            assertEquals(expected.int("queued_after_restart"), restarted.queuedCount, "$name: queued_after_restart")
        }
    }
}
