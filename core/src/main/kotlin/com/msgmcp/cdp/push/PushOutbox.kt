package com.msgmcp.cdp.push

import com.msgmcp.cdp.ClockAdjust
import com.msgmcp.cdp.ItemValidator
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.MsgmcpConfig
import com.msgmcp.cdp.MsgmcpError
import com.msgmcp.cdp.Timestamps

/**
 * Sends what the push client queued: receipts to PCL03 (at most 100 per call, never through the
 * CRM batch or its analytics consent gate) and consent changes to the CIG04 client batch as
 * identify items with context.push. Stateless: the caller owns the queues and applies results.
 */
internal class PushOutbox(private val config: MsgmcpConfig, private val http: PushHttp) {

    sealed class Outcome {
        /** [done] left the queue: accepted, duplicate, rejected or dropped as final. */
        class Done<T>(val done: List<T>) : Outcome()
        class Retry(val retryAfterSeconds: Long?) : Outcome()
        /** The identity token was refused: forget it and send the same items anonymously. */
        object IdentityRefused : Outcome()
    }

    fun sendReceipts(receipts: List<PendingReceipt>, nowMs: Long): Outcome {
        val chunk = receipts.take(PushContract.RECEIPTS_MAX_ITEMS)
        if (chunk.isEmpty()) return Outcome.Done(chunk)
        val body = JsonValue.obj(
            "receipts" to JsonValue.Arr(chunk.map { PushStateStore.receiptJson(it) }),
            "sent_at" to JsonValue.Str(Timestamps.format(nowMs)),
        )
        PushRequestValidator.validateReceipts(body)?.let {
            error(it, "dropped ${chunk.size} push receipts")
            return Outcome.Done(chunk)
        }
        return when (val result = http.post(PushContract.PATH_RECEIPTS, body.encode())) {
            is PushHttp.Result.Ok -> {
                // receipt_invalid and duplicates are final; SDKs must not retry or surface them.
                val rejected = (result.body?.get("rejected") as? JsonValue.Arr)?.items?.size ?: 0
                if (rejected > 0) config.callbacks.onDebug("server rejected $rejected push receipts (receipt_invalid)")
                Outcome.Done(chunk)
            }
            is PushHttp.Result.Retry -> Outcome.Retry(result.retryAfterSeconds)
            is PushHttp.Result.Failed -> {
                error(result.code ?: "http_${result.status}", "dropped ${chunk.size} push receipts after HTTP ${result.status}")
                Outcome.Done(chunk)
            }
        }
    }

    /** Context the consent items carry: device, anonymous id and, when sendable, the user. */
    class Identity(val deviceId: String, val anonymousId: String, val userId: String?, val identityToken: String?)

    fun sendConsents(consents: List<PendingConsent>, identity: Identity, nowMs: Long): Outcome {
        val dropped = ArrayList<PendingConsent>()
        val ready = ArrayList<Pair<PendingConsent, JsonValue.Obj>>()
        val hasToken = identity.identityToken != null && identity.userId != null
        for (consent in consents.take(PushContract.CONSENT_QUEUE_MAX)) {
            val stamp = Timestamps.parse(consent.timestamp)
            if (stamp == null || ClockAdjust.isTooOld(stamp, nowMs)) {
                error("too_old", "dropped push consent change: too_old")
                dropped.add(consent)
                continue
            }
            val item = item(consent, identity)
            val code = PushConsentValidator.validate(item, ItemValidator.Mode.CLIENT, hasToken)
            if (code != null) {
                error(code, "dropped push consent change: $code")
                dropped.add(consent)
            } else {
                ready.add(consent to item)
            }
        }
        if (ready.isEmpty()) return Outcome.Done(dropped)
        val fields = linkedMapOf<String, JsonValue>(
            "batch" to JsonValue.Arr(ready.map { it.second }),
            "sent_at" to JsonValue.Str(Timestamps.format(nowMs)),
        )
        if (hasToken) fields["identity_token"] = JsonValue.Str(identity.identityToken)
        val all = dropped + ready.map { it.first }
        return when (val result = http.post(PushContract.PATH_BATCH, JsonValue.Obj(fields).encode())) {
            is PushHttp.Result.Ok -> {
                rejectedCodes(result.body).forEach { error(it, "server rejected push consent change: $it") }
                Outcome.Done(all)
            }
            is PushHttp.Result.Retry -> Outcome.Retry(result.retryAfterSeconds)
            is PushHttp.Result.Failed ->
                if (result.status == 401 && result.code == "identity_token_invalid" && hasToken) {
                    Outcome.IdentityRefused
                } else {
                    error(result.code ?: "http_${result.status}", "dropped push consent changes after HTTP ${result.status}")
                    Outcome.Done(all)
                }
        }
    }

    /** The CIG04 identify item of one consent change (crm-vectors/push/consent-wording.json). */
    fun item(consent: PendingConsent, identity: Identity): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>(
            "type" to JsonValue.Str("identify"),
            "event_id" to JsonValue.Str(consent.eventId),
            "anonymous_id" to JsonValue.Str(identity.anonymousId),
            "timestamp" to JsonValue.Str(consent.timestamp),
        )
        if (identity.identityToken != null && identity.userId != null) fields["user_id"] = JsonValue.Str(identity.userId)
        fields["consent"] = JsonValue.Obj(
            PushConsentKind.values().filter { it in consent.values }
                .associate { it.wire to JsonValue.Str(if (consent.values.getValue(it)) "GRANTED" else "DENIED") },
        )
        val proof = linkedMapOf<String, JsonValue>(
            "device_id" to JsonValue.Str(identity.deviceId),
            "wording_hash" to JsonValue.Str(consent.wordingHash),
            "screen_id" to JsonValue.Str(consent.screenId),
        )
        if (consent.fromUnsubscribeAction) proof["action_id"] = JsonValue.Str(PushContract.UNSUBSCRIBE_ACTION_ID)
        fields["context"] = JsonValue.Obj(LinkedHashMap(config.contextJson().fields).apply { put("push", JsonValue.Obj(proof)) })
        return JsonValue.Obj(fields)
    }

    private fun rejectedCodes(body: JsonValue.Obj?): List<String> =
        (body?.get("rejected") as? JsonValue.Arr)?.items?.mapNotNull { (it as? JsonValue.Obj)?.string("code") }.orEmpty()

    private fun error(code: String, message: String) {
        config.callbacks.onError(MsgmcpError(code, message))
    }
}
