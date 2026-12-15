package com.msgmcp.cdp

/**
 * Local copy of the server's item checks, in the contract's x-rejection-precedence order. The SDK
 * runs it before queueing so an invalid call fails loudly on the device instead of being sent and
 * silently rejected; it mirrors validateItem in scripts/crm-vectors-reference.mjs exactly.
 */
object ItemValidator {
    enum class Mode { CLIENT, SECRET }

    private val itemKeys = mapOf(
        "track" to setOf("type", "event_id", "event", "anonymous_id", "user_id", "timestamp", "properties", "context"),
        "identify" to setOf("type", "event_id", "anonymous_id", "user_id", "timestamp", "traits", "consent", "context"),
    )
    private val contextShape = mapOf(
        "library" to setOf("name", "version"),
        "app" to setOf("id", "version", "build"),
        "os" to setOf("name", "version"),
    )

    fun isValidEventName(name: String): Boolean =
        Limits.EVENT_NAME.matches(name) && !Limits.SIX_DIGITS.containsMatchIn(name)

    /** True when a key or event name looks like it carries personal data (warn, never block). */
    fun piiHint(key: String): Boolean = Limits.PII_HINT.containsMatchIn(key)

    /** Returns the first rejection code for [item], or null when the server would accept it. */
    fun validate(item: JsonValue, mode: Mode, hasIdentityToken: Boolean): String? {
        if (item !is JsonValue.Obj) return "item_invalid"
        val allowed = item.string("type")?.let { itemKeys[it] } ?: return "item_invalid"
        if (item.fields.keys.any { it !in allowed }) return "item_invalid"
        val eventId = item.string("event_id")
        if (eventId == null || !Limits.EVENT_ID.matches(eventId)) return "invalid_event_id"
        val timestamp = item.string("timestamp")
        if (timestamp == null || Timestamps.parse(timestamp) == null) return "invalid_timestamp"
        if (item.has("anonymous_id") && item.string("anonymous_id")?.let { Limits.ANONYMOUS_ID.matches(it) } != true) {
            return "invalid_anonymous_id"
        }
        if (item.has("user_id") && item.string("user_id")?.let { Limits.USER_ID.matches(it) } != true) {
            return "invalid_user_id"
        }
        if (!item.has("anonymous_id") && !item.has("user_id")) return "identity_missing"
        val bodyCode = if (item.string("type") == "track") {
            if (item.string("event")?.let { isValidEventName(it) } != true) "invalid_event_name"
            else item["properties"]?.let { propertiesCode(it) }
        } else {
            item["traits"]?.let { traitsCode(it, mode == Mode.SECRET) } ?: item["consent"]?.let { consentCode(it) }
        }
        if (bodyCode != null) return bodyCode
        item["context"]?.let { context -> contextCode(context)?.let { return it } }
        if (mode == Mode.CLIENT) {
            if ((item.has("user_id") || item.has("traits")) && !hasIdentityToken) return "identity_token_required"
            if ((item["consent"] as? JsonValue.Obj)?.string("marketing") == "GRANTED") return "consent_not_allowed"
        }
        return null
    }

    fun propertiesCode(properties: JsonValue): String? {
        if (properties !is JsonValue.Obj || !objectValid(properties, 1)) return "properties_invalid"
        return if (properties.byteSize() > Limits.PROPERTIES_MAX_BYTES) "properties_too_large" else null
    }

    // A secret key's identify may carry traits.email (a non-empty string, or null to remove the
    // address) where the email channel runs; this SDK's publishable route keeps it reserved
    // (x-semantics.email_trait).
    fun traitsCode(traits: JsonValue, secret: Boolean = false): String? {
        if (traits !is JsonValue.Obj || traits.fields.size > Limits.TRAITS_MAX_KEYS) return "traits_invalid"
        for ((key, value) in traits.fields) {
            if (!Limits.TRAIT_KEY.matches(key)) return "traits_invalid"
            val ok = when (value) {
                JsonValue.Null, is JsonValue.Bool, is JsonValue.Num -> true
                is JsonValue.Str -> codePoints(value.value) <= Limits.TRAIT_STRING_MAX_CHARS
                else -> false
            }
            if (!ok) return "traits_invalid"
        }
        val email = traits.fields["email"]
        if (secret && email != null && email != JsonValue.Null && (email !is JsonValue.Str || email.value.isEmpty())) return "traits_invalid"
        val reserved = traits.fields.keys.any { it in Limits.RESERVED_TRAITS && !(secret && it == "email") }
        return if (reserved) "trait_reserved" else null
    }

    private fun consentCode(consent: JsonValue): String? {
        if (consent !is JsonValue.Obj || consent.fields.isEmpty()) return "consent_invalid"
        val valid = consent.fields.all { (key, value) ->
            (key == "analytics" || key == "marketing") &&
                (value == JsonValue.Str("GRANTED") || value == JsonValue.Str("DENIED"))
        }
        return if (valid) null else "consent_invalid"
    }

    private fun contextCode(context: JsonValue): String? {
        if (context !is JsonValue.Obj) return "context_invalid"
        fun short(value: JsonValue?) = value is JsonValue.Str && codePoints(value.value) <= Limits.CONTEXT_STRING_MAX_CHARS
        for ((key, value) in context.fields) {
            val shape = contextShape[key]
            when {
                key == "locale" || key == "timezone" -> if (!short(value)) return "context_invalid"
                shape != null -> {
                    if (value !is JsonValue.Obj) return "context_invalid"
                    if (!value.fields.all { (field, entry) -> field in shape && short(entry) }) return "context_invalid"
                    // The reference uses JS truthiness, so an empty name or version also fails.
                    if (key == "library" && (value.string("name").isNullOrEmpty() || value.string("version").isNullOrEmpty())) {
                        return "context_invalid"
                    }
                }
                else -> return "context_invalid"
            }
        }
        return if (context.byteSize() > Limits.CONTEXT_MAX_BYTES) "context_too_large" else null
    }

    // Depth counts the properties object as 1 and each nested container as one more level.
    private fun propertyValueValid(value: JsonValue, depth: Int): Boolean = when (value) {
        is JsonValue.Str -> utf8Length(value.value) <= Limits.PROPERTY_STRING_MAX_BYTES
        is JsonValue.Num, is JsonValue.Bool, JsonValue.Null -> true
        is JsonValue.Arr -> depth < Limits.PROPERTIES_MAX_DEPTH &&
            value.items.size <= Limits.PROPERTIES_MAX_ARRAY_ITEMS &&
            value.items.all { propertyValueValid(it, depth + 1) }
        is JsonValue.Obj -> depth < Limits.PROPERTIES_MAX_DEPTH && objectValid(value, depth + 1)
    }

    private fun objectValid(obj: JsonValue.Obj, depth: Int): Boolean =
        obj.fields.size <= Limits.PROPERTIES_MAX_KEYS &&
            obj.fields.all { (key, value) -> Limits.PROPERTY_KEY.matches(key) && propertyValueValid(value, depth) }

    internal fun codePoints(text: String): Int = text.codePointCount(0, text.length)

    // Counts like Node's Buffer.byteLength: a lone surrogate becomes U+FFFD, three bytes, where
    // Java's encoder would substitute a single '?'.
    internal fun utf8Length(text: String): Int {
        var total = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            total += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return total
    }
}
