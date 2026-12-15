package com.msgmcp.cdp.push

import com.msgmcp.cdp.ItemValidator
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.Limits

/**
 * Validates a CIG04 identify item that carries push consent (crm-ingest x-semantics.push_consent,
 * crm-vectors/push/consent-wording.json). The push parts (consent.push_ad, consent.push_night and
 * context.push) are checked here; everything else goes through the CRM [ItemValidator]. The first
 * code in x-rejection-precedence order wins, as on the server.
 */
object PushConsentValidator {
    private val PRECEDENCE = listOf(
        "item_invalid", "invalid_event_id", "invalid_timestamp", "invalid_anonymous_id", "invalid_user_id",
        "identity_missing", "invalid_event_name", "properties_invalid", "properties_too_large", "traits_invalid",
        "trait_reserved", "consent_invalid", "context_invalid", "context_too_large", "identity_token_required",
        "consent_not_allowed", "consent_wording_required",
    )
    private val pushKinds = PushConsentKind.values().map { it.wire }.toSet()
    private val contextPushKeys = setOf("device_id", "wording_hash", "screen_id", "action_id")
    private val consentValues = setOf(JsonValue.Str("GRANTED"), JsonValue.Str("DENIED"))

    fun validate(item: JsonValue, mode: ItemValidator.Mode, hasIdentityToken: Boolean): String? {
        if (item !is JsonValue.Obj) return "item_invalid"
        val consent = item["consent"] as? JsonValue.Obj
        val pushConsent = consent?.fields?.filterKeys { it in pushKinds }.orEmpty()
        val context = item["context"] as? JsonValue.Obj
        val contextPush = context?.get("push")
        val codes = ArrayList<String?>()
        codes.add(ItemValidator.validate(strip(item, consent, pushConsent, context), mode, hasIdentityToken))
        if (pushConsent.values.any { it !in consentValues }) codes.add("consent_invalid")
        if (contextPush != null && (item.string("type") != "identify" || !contextPushValid(contextPush))) {
            codes.add("context_invalid")
        }
        if (context != null && contextPush != null && context.byteSize() > Limits.CONTEXT_MAX_BYTES) codes.add("context_too_large")
        if (mode == ItemValidator.Mode.CLIENT && pushConsent.isNotEmpty()) {
            val proof = contextPush as? JsonValue.Obj
            if (proof?.has("action_id") == true && pushConsent.values.any { it == JsonValue.Str("GRANTED") }) {
                codes.add("consent_not_allowed")
            }
            if (proof == null || !proof.has("wording_hash") || !proof.has("screen_id")) codes.add("consent_wording_required")
        }
        return codes.filterNotNull().minByOrNull { PRECEDENCE.indexOf(it).let { index -> if (index < 0) Int.MAX_VALUE else index } }
    }

    // Removes the push members so the CRM validator sees the item a pre-push server would.
    private fun strip(
        item: JsonValue.Obj,
        consent: JsonValue.Obj?,
        pushConsent: Map<String, JsonValue>,
        context: JsonValue.Obj?,
    ): JsonValue.Obj {
        val fields = LinkedHashMap(item.fields)
        if (consent != null && pushConsent.isNotEmpty()) {
            val rest = consent.without(*pushConsent.keys.toTypedArray())
            if (rest.fields.isEmpty()) fields.remove("consent") else fields["consent"] = rest
        }
        if (context != null && context.has("push")) {
            val rest = context.without("push")
            if (rest.fields.isEmpty()) fields.remove("context") else fields["context"] = rest
        }
        return JsonValue.Obj(fields)
    }

    private fun contextPushValid(value: JsonValue): Boolean {
        if (value !is JsonValue.Obj || value.fields.keys.any { it !in contextPushKeys }) return false
        if (value.string("device_id")?.let { PushContract.DEVICE_ID.matches(it) } != true) return false
        if (value.has("wording_hash") && value.string("wording_hash")?.let { PushContract.WORDING_HASH.matches(it) } != true) {
            return false
        }
        if (value.has("screen_id") && value.string("screen_id")?.let { PushContract.SCREEN_ID.matches(it) } != true) {
            return false
        }
        return !value.has("action_id") || value.string("action_id") == PushContract.UNSUBSCRIBE_ACTION_ID
    }
}
