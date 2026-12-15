package com.msgmcp.cdp

/**
 * Values copied from contracts/v1/crm-ingest.schema.json (x-limits and x-sdk-guidance). The
 * contract is frozen, and the vendored vectors fail the tests if any of these drift from it.
 */
object Limits {
    const val CLIENT_BATCH_MAX_ITEMS = 100
    const val CLIENT_BATCH_MAX_BYTES = 65536
    const val PROPERTIES_MAX_BYTES = 8192
    const val PROPERTIES_MAX_KEYS = 64
    const val PROPERTIES_MAX_ARRAY_ITEMS = 64
    const val PROPERTIES_MAX_DEPTH = 2
    const val PROPERTY_STRING_MAX_BYTES = 1024
    const val TRAITS_MAX_KEYS = 100
    const val TRAIT_STRING_MAX_CHARS = 256
    const val CONTEXT_MAX_BYTES = 1024
    const val CONTEXT_STRING_MAX_CHARS = 64
    const val CLOCK_SKEW_THRESHOLD_MS = 60_000L
    const val PAST_WINDOW_MS = 2_592_000_000L
    const val FUTURE_WINDOW_MS = 600_000L
    /** x-semantics.clock_skew: a raw timestamp older than 34 days is too_old whatever sent_at says. */
    const val RAW_PAST_WINDOW_MS = 2_937_600_000L

    /**
     * Per-item answers a retry cannot change: the event name needs registering with a secret key
     * or in the console, the id or timestamp is out of contract, or the profile denied analytics
     * (dropped_consent is the person's choice, not a failure).
     */
    val QUIET_REJECTIONS = setOf("event_name_unregistered", "invalid_event_id", "dropped_consent", "too_old")

    const val QUEUE_MAX_ITEMS = 500
    const val FLUSH_INTERVAL_MS = 5_000L
    const val FLUSH_AT_ITEMS = 20
    const val TOKEN_EXPIRY_MARGIN_S = 30L
    const val BACKOFF_BASE_MS = 1_000L
    const val BACKOFF_MAX_MS = 60_000L

    val RESERVED_TRAITS = setOf("email", "name", "external_id")

    val EVENT_NAME = Regex("^[a-z][a-z0-9_.:]{0,63}$")
    val EVENT_ID = Regex("^[!-~]{1,128}$")
    val ANONYMOUS_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
    // Java regex character classes match whole code points, matching the JS reference's /u flag.
    val USER_ID = Regex("^[^\\u0000-\\u001f\\u007f]{1,128}$")
    val TIMESTAMP = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(\\.[0-9]{1,3})?Z$")
    val PROPERTY_KEY = Regex("^[A-Za-z0-9_.:-]{1,64}$")
    val TRAIT_KEY = Regex("^[a-z][a-z0-9_]{0,39}$")
    val PII_HINT = Regex(
        "(^|[_.:-])(phone|mobile|tel|email|mail|rrn|jumin|ssn|card|password|passwd)([_.:-]|$)",
        RegexOption.IGNORE_CASE,
    )
    internal val SIX_DIGITS = Regex("[0-9]{6}")
}
