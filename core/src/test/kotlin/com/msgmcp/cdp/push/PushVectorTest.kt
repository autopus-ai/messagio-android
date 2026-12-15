package com.msgmcp.cdp.push

import com.msgmcp.cdp.ItemValidator
import com.msgmcp.cdp.JsonValue
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Runs the vendored contracts/v1/crm-vectors/push set against the Kotlin port (Android cases). */
class PushVectorTest {
    private fun JsonValue.Obj.str(key: String) = (this[key] as? JsonValue.Str)?.value
    private fun JsonValue.Obj.bool(key: String) = this[key] == JsonValue.Bool(true)

    @Test
    fun `payload-render android cases`() {
        val cases = PushVectors.cases(PushVectors.load("payload-render")).filter { it.str("platform") == "android" }
        assertEquals(5, cases.size)
        for (c in cases) {
            val spec = PushPayload.parse(PushVectors.stringMap(c["message"]))
            val expected = c["expected"]
            if (expected == JsonValue.Null) assertNull(spec, c.str("name")) else assertEquals(expected, specJson(spec!!), c.str("name"))
        }
    }

    @Test
    fun `ad-action android cases`() {
        val doc = PushVectors.load("ad-action")
        val action = doc["unsubscribe_action"] as JsonValue.Obj
        assertEquals(PushContract.UNSUBSCRIBE_ACTION_ID, action.str("id"))
        assertEquals(PushContract.UNSUBSCRIBE_LABEL, action.str("label"))
        val cases = PushVectors.cases(doc).filter { it.str("platform") == "android" }
        assertEquals(3, cases.size)
        for (c in cases) {
            val spec = PushPayload.parse(PushVectors.stringMap(c["message"]))!!
            assertEquals(c["expected_actions"], JsonValue.Arr(spec.actions.map { actionJson(it) }), c.str("name"))
            assertTrue(spec.actions.size <= 3)
        }
        val consent = doc["consent"] as JsonValue.Obj
        assertNull(PushConsentValidator.validate(consent["item"]!!, ItemValidator.Mode.CLIENT, false))
        assertEquals(
            consent.str("result_notice"),
            PushConsentNotice.text("메시지오", "2026-10-14", PushConsentKind.PUSH_AD, granted = false),
        )
    }

    @Test
    fun `golden android payloads match the server's testdata when the repository is present`() {
        val goldenDir = File("../../../apps/api/internal/pushpayload/testdata")
        if (!goldenDir.isDirectory) return
        val cases = PushVectors.cases(PushVectors.load("payload-render")).filter { it.str("platform") == "android" && it.has("golden") }
        for (c in cases) {
            val golden = JsonValue.parse(File(goldenDir, c.str("golden") + ".json").readText()) as JsonValue.Obj
            assertEquals(golden["payload"], c["message"], c.str("name"))
        }
    }

    @Test
    fun `consent wording, hash, warning and notices`() {
        val doc = PushVectors.load("consent-wording")
        assertEquals(PushContract.DEFAULT_WORDING, doc.str("default_wording"))
        assertEquals(PushContract.DEFAULT_SCREEN_ID, doc.str("default_screen_id"))
        for (w in PushVectors.cases(doc, "wordings")) {
            val resolved = PushConsentWording.resolve(w.str("configured"))
            assertEquals(w.str("effective"), resolved.effective, w.str("name"))
            assertEquals(w.str("wording_hash"), resolved.hash, w.str("name"))
            assertEquals(w.bool("warning"), resolved.warning, w.str("name"))
        }
        for (n in PushVectors.cases(doc, "notices")) {
            val kind = PushConsentKind.values().first { it.wire == n.str("kind") }
            assertEquals(n.str("text"), PushConsentNotice.text(n.str("sender")!!, n.str("date")!!, kind, n.str("value") == "GRANTED"))
        }
    }

    @Test
    fun `consent items follow the precedence order`() {
        val items = PushVectors.cases(PushVectors.load("consent-wording"), "items")
        assertEquals(19, items.size)
        for (c in items) {
            val mode = if (c.str("mode") == "client") ItemValidator.Mode.CLIENT else ItemValidator.Mode.SECRET
            assertEquals(c.str("expected"), PushConsentValidator.validate(c["item"]!!, mode, c.bool("identity_token")), c.str("name"))
        }
    }

    @Test
    fun `registration requests and permission mapping`() {
        val doc = PushVectors.load("registration")
        for (c in PushVectors.cases(doc)) {
            assertEquals(c.str("expected"), PushRequestValidator.validateRegister(c["request"]!!), c.str("name"))
        }
        val android = PushVectors.cases(doc, "permission_mapping").filter { it.str("platform") == "android" }
        assertEquals(5, android.size)
        for (m in android) {
            val state = AndroidNotificationState.fromOsValue(m.str("os_value")!!)!!
            assertEquals(m.str("permission"), state.permission.wire, m.str("os_value"))
        }
        assertEquals(PushPermission.values().map { it.wire }.toSet(), PushVectors.cases(doc, "permission_mapping").map { it.str("permission") }.toSet())
    }

    @Test
    fun `test enrollment requests`() {
        val doc = PushVectors.load("registration")["test_enrollment"] as JsonValue.Obj
        val cases = PushVectors.cases(doc)
        assertEquals(10, cases.size)
        for (c in cases) {
            assertEquals(c.str("expected"), PushRequestValidator.validateRegister(c["request"]!!), c.str("name"))
            val enrollment = (c["request"] as JsonValue.Obj)["test_enrollment"]
            if (c["expected"] == JsonValue.Null && enrollment != null) {
                assertTrue(PushContract.TEST_ENROLLMENT.matches((enrollment as JsonValue.Str).value), c.str("name"))
            }
        }
        val codes = PushVectors.cases(doc, "redemption").associate { it.str("code") to (it["status"] as JsonValue.Num).value.toInt() }
        assertEquals(mapOf("test_enrollment_invalid" to 403, "test_device_limit" to 409), codes)
    }

    @Test
    fun `android notification state observation`() {
        assertEquals(AndroidNotificationState.PRE33_ENABLED, AndroidNotificationState.observe(32, granted = true, askedBefore = false))
        assertEquals(AndroidNotificationState.PRE33_DISABLED, AndroidNotificationState.observe(30, granted = false, askedBefore = true))
        assertEquals(AndroidNotificationState.GRANTED, AndroidNotificationState.observe(33, granted = true, askedBefore = false))
        assertEquals(AndroidNotificationState.REFUSED, AndroidNotificationState.observe(34, granted = false, askedBefore = true))
        assertEquals(AndroidNotificationState.NOT_ASKED, AndroidNotificationState.observe(35, granted = false, askedBefore = false))
    }

    @Test
    fun `token rotation sdk decisions and rejected requests`() {
        val doc = PushVectors.load("token-rotation")
        for (c in PushVectors.cases(doc, "sdk")) {
            val ack = (c["acknowledged"] as? JsonValue.Obj)?.let { a ->
                PushAcknowledgement(
                    token = a.str("token")!!, permission = PushPermission.fromWire(a.str("permission"))!!,
                    userId = a.str("user_id"), context = PushVectors.stringMap(a["context"]),
                    atMs = (a["at_ms"] as JsonValue.Num).value.toLong(), deviceId = null, subscribed = true,
                )
            }
            val cur = c["current"] as JsonValue.Obj
            val snapshot = PushRegistrationSnapshot(
                token = cur.str("token")!!, permission = PushPermission.fromWire(cur.str("permission"))!!,
                userId = cur.str("user_id"), reset = cur.bool("reset"), context = PushVectors.stringMap(cur["context"]),
            )
            val decision = PushRegistrationPolicy.decide(ack, snapshot, (c["now_ms"] as JsonValue.Num).value.toLong())
            val expected = c["expected"] as JsonValue.Obj
            assertEquals(expected.bool("send"), decision.send, c.str("name"))
            assertEquals(expected.str("previous_token"), decision.previousToken, c.str("name"))
        }
        for (c in PushVectors.cases(doc, "rejected")) {
            assertEquals(c.str("expected"), PushRequestValidator.validateRegister(c["request"]!!), c.str("name"))
        }
    }

    @Test
    fun `receipt batch requests`() {
        val doc = PushVectors.load("receipt-batch")
        for (c in PushVectors.cases(doc, "requests")) {
            val body = (c["body"] as? JsonValue.Obj) ?: (c["repeat"] as JsonValue.Obj).let { r ->
                val count = (r["count"] as JsonValue.Num).value.toInt()
                JsonValue.obj("receipts" to JsonValue.Arr(List(count) { r["receipt"]!! }), "sent_at" to r["sent_at"]!!)
            }
            assertEquals(c.str("expected"), PushRequestValidator.validateReceipts(body), c.str("name"))
        }
        val events = PushVectors.cases(doc, "transitions").map { it.str("event") }.toSet()
        assertEquals(PushReceiptEvent.values().map { it.wire }.toSet(), events)
    }

    private fun specJson(spec: PushNotificationSpec): JsonValue.Obj = JsonValue.obj(
        "receipt_token" to str(spec.receiptToken),
        "title" to JsonValue.Str(spec.title),
        "body" to JsonValue.Str(spec.body),
        "image" to str(spec.image),
        "ad" to JsonValue.Bool(spec.ad),
        "tap" to JsonValue.obj("kind" to JsonValue.Str(spec.tap.kind.wire), "target" to str(spec.tap.target)),
        "actions" to JsonValue.Arr(spec.actions.map { actionJson(it) }),
        "data" to JsonValue.Obj(spec.data.mapValues { JsonValue.Str(it.value) }),
        "channel_id" to JsonValue.Str(spec.channelId),
        "thread" to str(spec.thread),
    )

    private fun actionJson(action: PushAction): JsonValue.Obj = JsonValue.obj(
        "id" to JsonValue.Str(action.id),
        "label" to JsonValue.Str(action.label),
        "opens" to JsonValue.Str(action.opens.wire),
        "target" to str(action.target),
        "receipt" to str(action.receipt?.wire),
    )

    private fun str(value: String?): JsonValue = value?.let { JsonValue.Str(it) } ?: JsonValue.Null
}
