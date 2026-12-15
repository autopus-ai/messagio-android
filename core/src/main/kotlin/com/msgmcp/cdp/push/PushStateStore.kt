package com.msgmcp.cdp.push

import com.msgmcp.cdp.JsonParseException
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.KeyValueStore

/** One receipt waiting for PCL03. */
data class PendingReceipt(val receiptToken: String, val event: PushReceiptEvent, val timestamp: String)

/**
 * One consent change waiting for the client batch. It is kept until the device has a device_id,
 * because the device subject is what an SDK consent writes.
 */
data class PendingConsent(
    val eventId: String,
    val timestamp: String,
    val values: Map<PushConsentKind, Boolean>,
    val wordingHash: String,
    val screenId: String,
    val fromUnsubscribeAction: Boolean,
)

/** Registration facts that survive a restart. The identity token itself is kept in memory only. */
data class PushRegistrationState(
    val token: String? = null,
    val permission: PushPermission = PushPermission.UNKNOWN,
    val userId: String? = null,
    val resetPending: Boolean = false,
    val acknowledged: PushAcknowledgement? = null,
    /** The last consent this device set per kind (true granted, false denied), for the consent UI. */
    val consent: Map<PushConsentKind, Boolean> = emptyMap(),
)

/** Persists push state as small JSON documents in the CRM SDK's [KeyValueStore]. */
internal class PushStateStore(private val kv: KeyValueStore) {

    fun loadState(): PushRegistrationState {
        val obj = read(KEY_STATE) as? JsonValue.Obj ?: return PushRegistrationState()
        return PushRegistrationState(
            token = obj.string("token"),
            permission = PushPermission.fromWire(obj.string("permission")) ?: PushPermission.UNKNOWN,
            userId = obj.string("user_id"),
            resetPending = obj["reset_pending"] == JsonValue.Bool(true),
            acknowledged = (obj["ack"] as? JsonValue.Obj)?.let { ack(it) },
            consent = kinds(obj["consent"]),
        )
    }

    fun saveState(state: PushRegistrationState) {
        val fields = linkedMapOf<String, JsonValue>("permission" to JsonValue.Str(state.permission.wire))
        state.token?.let { fields["token"] = JsonValue.Str(it) }
        state.userId?.let { fields["user_id"] = JsonValue.Str(it) }
        if (state.resetPending) fields["reset_pending"] = JsonValue.Bool(true)
        state.acknowledged?.let { fields["ack"] = ackJson(it) }
        if (state.consent.isNotEmpty()) fields["consent"] = kindsJson(state.consent)
        kv.put(KEY_STATE, JsonValue.Obj(fields).encode())
    }

    /**
     * The console test-device enrollment token waiting for the next PCL01 call. It is kept under
     * its own key, never inside the acknowledged registration, so it is dropped on its own.
     */
    fun loadTestEnrollment(): String? = kv.get(KEY_TEST_ENROLLMENT)?.takeIf { PushContract.TEST_ENROLLMENT.matches(it) }

    fun saveTestEnrollment(token: String?) {
        if (token == null) kv.remove(KEY_TEST_ENROLLMENT) else kv.put(KEY_TEST_ENROLLMENT, token)
    }

    fun loadReceipts(): List<PendingReceipt> = items(KEY_RECEIPTS).mapNotNull { obj ->
        val token = obj.string("receipt_token") ?: return@mapNotNull null
        val event = PushReceiptEvent.fromWire(obj.string("event")) ?: return@mapNotNull null
        PendingReceipt(token, event, obj.string("timestamp") ?: return@mapNotNull null)
    }

    fun saveReceipts(receipts: List<PendingReceipt>) {
        val items = receipts.map { receiptJson(it) }
        if (items.isEmpty()) kv.remove(KEY_RECEIPTS) else kv.put(KEY_RECEIPTS, JsonValue.Arr(items).encode())
    }

    fun loadConsents(): List<PendingConsent> = items(KEY_CONSENTS).mapNotNull { obj ->
        PendingConsent(
            eventId = obj.string("event_id") ?: return@mapNotNull null,
            timestamp = obj.string("timestamp") ?: return@mapNotNull null,
            values = kinds(obj["values"]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
            wordingHash = obj.string("wording_hash") ?: return@mapNotNull null,
            screenId = obj.string("screen_id") ?: return@mapNotNull null,
            fromUnsubscribeAction = obj["unsubscribe_action"] == JsonValue.Bool(true),
        )
    }

    fun saveConsents(consents: List<PendingConsent>) {
        val items = consents.map {
            JsonValue.obj(
                "event_id" to JsonValue.Str(it.eventId),
                "timestamp" to JsonValue.Str(it.timestamp),
                "values" to kindsJson(it.values),
                "wording_hash" to JsonValue.Str(it.wordingHash),
                "screen_id" to JsonValue.Str(it.screenId),
                "unsubscribe_action" to JsonValue.Bool(it.fromUnsubscribeAction),
            )
        }
        if (items.isEmpty()) kv.remove(KEY_CONSENTS) else kv.put(KEY_CONSENTS, JsonValue.Arr(items).encode())
    }

    private fun read(key: String): JsonValue? {
        val text = kv.get(key) ?: return null
        return try {
            JsonValue.parse(text)
        } catch (_: JsonParseException) {
            null
        }
    }

    private fun items(key: String): List<JsonValue.Obj> =
        (read(key) as? JsonValue.Arr)?.items?.filterIsInstance<JsonValue.Obj>().orEmpty()

    private fun ack(obj: JsonValue.Obj): PushAcknowledgement? = PushAcknowledgement(
        token = obj.string("token") ?: return null,
        permission = PushPermission.fromWire(obj.string("permission")) ?: return null,
        userId = obj.string("user_id"),
        context = (obj["context"] as? JsonValue.Obj)?.fields
            ?.mapNotNull { (key, value) -> (value as? JsonValue.Str)?.let { key to it.value } }?.toMap().orEmpty(),
        atMs = (obj["at_ms"] as? JsonValue.Num)?.value?.toLong() ?: return null,
        deviceId = obj.string("device_id"),
        subscribed = obj["subscribed"] == JsonValue.Bool(true),
        anonymousId = obj.string("anonymous_id"),
    )

    private fun ackJson(ack: PushAcknowledgement): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>(
            "token" to JsonValue.Str(ack.token),
            "permission" to JsonValue.Str(ack.permission.wire),
            "context" to JsonValue.Obj(ack.context.mapValues { JsonValue.Str(it.value) }),
            "at_ms" to JsonValue.Num(ack.atMs.toDouble()),
            "subscribed" to JsonValue.Bool(ack.subscribed),
        )
        ack.userId?.let { fields["user_id"] = JsonValue.Str(it) }
        ack.deviceId?.let { fields["device_id"] = JsonValue.Str(it) }
        ack.anonymousId?.let { fields["anonymous_id"] = JsonValue.Str(it) }
        return JsonValue.Obj(fields)
    }

    private fun kinds(value: JsonValue?): Map<PushConsentKind, Boolean> {
        val obj = value as? JsonValue.Obj ?: return emptyMap()
        return PushConsentKind.values().mapNotNull { kind ->
            when (obj.string(kind.wire)) {
                "GRANTED" -> kind to true
                "DENIED" -> kind to false
                else -> null
            }
        }.toMap()
    }

    private fun kindsJson(values: Map<PushConsentKind, Boolean>): JsonValue.Obj =
        JsonValue.Obj(values.entries.associate { (kind, granted) -> kind.wire to JsonValue.Str(if (granted) "GRANTED" else "DENIED") })

    companion object {
        const val KEY_STATE = "msgmcp.push.state"
        const val KEY_RECEIPTS = "msgmcp.push.receipts"
        const val KEY_CONSENTS = "msgmcp.push.consents"
        const val KEY_TEST_ENROLLMENT = "msgmcp.push.test_enrollment"

        fun receiptJson(receipt: PendingReceipt): JsonValue.Obj = JsonValue.obj(
            "receipt_token" to JsonValue.Str(receipt.receiptToken),
            "event" to JsonValue.Str(receipt.event.wire),
            "timestamp" to JsonValue.Str(receipt.timestamp),
        )
    }
}
