package com.msgmcp.cdp.push

import com.msgmcp.cdp.ItemValidator
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.Limits
import com.msgmcp.cdp.testToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PushConsentReceiptTest {
    private val batch = PushContract.PATH_BATCH
    private val receipts = PushContract.PATH_RECEIPTS
    private val defaultHash = "a01ea37c794aadaa8b0f11c9cc89987a56be32d08b2170d7fcce37c62d5225ba"

    private fun items(h: PushHarness): List<JsonValue.Obj> =
        h.transport.bodies(batch).flatMap { body -> (body["batch"] as JsonValue.Arr).items.map { it as JsonValue.Obj } }

    @Test
    fun `consent waits for the device id, then travels as an identify item with wording proof`() {
        val h = PushHarness()
        val push = h.push()
        val result = push.setPushConsent(ad = true, night = true)
        assertTrue(result.recorded)
        assertEquals(
            listOf("메시지오 / 2026-09-21 / 앱 푸시 광고 수신 동의 / 처리 완료", "메시지오 / 2026-09-21 / 앱 푸시 야간 광고 수신 동의 / 처리 완료"),
            result.notices,
        )
        assertEquals(mapOf(PushConsentKind.PUSH_AD to true, PushConsentKind.PUSH_NIGHT to true), push.consent)
        h.scheduler.advance(60_000)
        assertTrue(h.transport.requests.isEmpty())

        push.setToken("tok-a")
        h.scheduler.runDue()
        val sent = items(h)
        assertEquals(1, sent.size)
        val item = sent[0]
        assertNull(PushConsentValidator.validate(item, ItemValidator.Mode.CLIENT, false))
        assertEquals(JsonValue.obj("push_ad" to JsonValue.Str("GRANTED"), "push_night" to JsonValue.Str("GRANTED")), item["consent"])
        val proof = (item["context"] as JsonValue.Obj)["push"] as JsonValue.Obj
        assertEquals(TEST_DEVICE_ID, proof.string("device_id"))
        assertEquals(defaultHash, proof.string("wording_hash"))
        assertEquals(PushContract.DEFAULT_SCREEN_ID, proof.string("screen_id"))
        assertEquals(h.cdp.currentAnonymousId, item.string("anonymous_id"))
        assertFalse(item.has("user_id"))
        assertFalse(h.transport.bodies(batch)[0].has("identity_token"))
        h.scheduler.advance(60_000)
        assertEquals(1, items(h).size)
    }

    @Test
    fun `an identified consent writes both subjects with the identity token`() {
        val h = PushHarness()
        val push = h.push()
        push.setToken("tok-a")
        val token = testToken("user-42", h.nowSeconds() + 3600)
        push.identify("user-42", token)
        h.scheduler.runDue()
        push.setPushConsent(ad = false)
        h.scheduler.runDue()
        val body = h.transport.bodies(batch).single()
        assertEquals(token, body.string("identity_token"))
        val item = (body["batch"] as JsonValue.Arr).items.single() as JsonValue.Obj
        assertEquals("user-42", item.string("user_id"))
        assertNull(PushConsentValidator.validate(item, ItemValidator.Mode.CLIENT, true))
    }

    @Test
    fun `a wording without 광고 warns and records the default wording`() {
        val h = PushHarness()
        val push = h.push(wording = "혜택 알림 동의")
        assertEquals(1, h.callbacks.warnings.size)
        val result = push.setPushConsent(ad = true)
        assertTrue(result.wording.warning)
        assertEquals(PushContract.DEFAULT_WORDING, result.wording.effective)
        assertEquals(defaultHash, result.wording.hash)
        assertEquals(2, h.callbacks.warnings.size)
    }

    @Test
    fun `the unsubscribe action denies with its action id and nothing changes is refused`() {
        val h = PushHarness()
        val push = h.push()
        push.setToken("tok-a")
        h.scheduler.runDue()
        val result = push.unsubscribeFromAction()
        assertEquals(listOf("메시지오 / 2026-09-21 / 앱 푸시 광고 수신 거부 / 처리 완료"), result.notices)
        h.scheduler.runDue()
        val item = items(h).single()
        assertEquals(JsonValue.obj("push_ad" to JsonValue.Str("DENIED")), item["consent"])
        val proof = (item["context"] as JsonValue.Obj)["push"] as JsonValue.Obj
        assertEquals(PushContract.UNSUBSCRIBE_ACTION_ID, proof.string("action_id"))
        val empty = push.setPushConsent()
        assertFalse(empty.recorded)
        assertEquals("consent_invalid", empty.error)
    }

    @Test
    fun `server rejections of a consent item are reported and not retried`() {
        val h = PushHarness()
        val push = h.push()
        push.setToken("tok-a")
        h.scheduler.runDue()
        h.transport.respond(batch, 200, """{"accepted":0,"duplicate":0,"rejected":[{"index":0,"code":"context_invalid"}]}""")
        push.setPushConsent(ad = true)
        h.scheduler.advance(60_000)
        assertEquals(1, h.transport.bodies(batch).size)
        assertEquals("context_invalid", h.callbacks.errors.last().code)
    }

    @Test
    fun `receipts batch at most 100 per call on the flush timer and skip duplicates`() {
        val h = PushHarness()
        val push = h.push()
        h.scheduler.runDue()
        repeat(150) { push.recordReceipt("rt.v1.$it", PushReceiptEvent.DELIVERED) }
        push.recordReceipt("rt.v1.0", PushReceiptEvent.DELIVERED)
        push.recordReceipt(null, PushReceiptEvent.OPENED)
        push.recordReceipt("bad token", PushReceiptEvent.OPENED)
        h.scheduler.advance(Limits.FLUSH_INTERVAL_MS - 1)
        assertTrue(h.transport.requests.isEmpty())
        h.scheduler.advance(1)
        val bodies = h.transport.bodies(receipts)
        assertEquals(listOf(100, 50), bodies.map { (it["receipts"] as JsonValue.Arr).items.size })
        bodies.forEach { assertNull(PushRequestValidator.validateReceipts(it)) }
        assertTrue(h.transport.bodies(batch).isEmpty())
        assertNull(h.keyValueStore.get(PushStateStore.KEY_RECEIPTS))
    }

    @Test
    fun `receipts survive a network failure and a restart, and a 422 drops them`() {
        val h = PushHarness()
        val push = h.push()
        h.transport.failNetwork(receipts)
        push.recordReceipt("rt.v1.a", PushReceiptEvent.OPENED)
        push.flush()
        h.scheduler.runDue()
        assertEquals(1, h.transport.bodies(receipts).size)
        val restarted = PushHarness(scheduler = h.scheduler, transport = h.transport, keyValueStore = h.keyValueStore)
        restarted.push()
        h.scheduler.advance(60_000)
        val sent = h.transport.bodies(receipts)
        assertTrue(sent.size >= 2)
        val receipt = (sent.last()["receipts"] as JsonValue.Arr).items.single() as JsonValue.Obj
        assertEquals("opened", receipt.string("event"))
        assertNull(h.keyValueStore.get(PushStateStore.KEY_RECEIPTS))

        h.transport.respond(receipts, 422, """{"error":{"code":"validation_error","message":"bad"}}""")
        push.recordReceipt("rt.v1.b", PushReceiptEvent.DISMISSED)
        push.flush()
        h.scheduler.advance(60_000)
        assertEquals("validation_error", h.callbacks.errors.last().code)
        assertNull(h.keyValueStore.get(PushStateStore.KEY_RECEIPTS))
    }
}
