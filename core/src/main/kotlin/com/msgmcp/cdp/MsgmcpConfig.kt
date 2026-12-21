package com.msgmcp.cdp

import java.util.Locale
import java.util.TimeZone

/** Device facts sent as item context. Nothing here identifies a person (no IP, UA or location). */
data class DeviceContext(
    val appId: String,
    val appVersion: String? = null,
    val osVersion: String? = null,
    val locale: String = Locale.getDefault().toLanguageTag(),
    val timezone: String = TimeZone.getDefault().id,
)

/** Something worth surfacing to the host app: a dropped item, a rejected batch, a PII hint. */
data class MsgmcpError(val code: String, val message: String)

interface MsgmcpCallbacks {
    /** An item was dropped (invalid, too old, too large) or a batch failed permanently. */
    fun onError(error: MsgmcpError) {}

    /** Advisory only, e.g. an event name or property key that looks like personal data. */
    fun onWarning(message: String) {}

    /**
     * Debug detail the app need not act on, such as the first item the server dropped with each
     * quiet code (event_name_unregistered, invalid_event_id, dropped_consent, too_old).
     */
    fun onDebug(message: String) {}
}

class MsgmcpConfig(
    /** Publishable key, pk_ followed by 32 hex characters. Not a secret. */
    val publishableKey: String,
    /**
     * API origin such as https://api.example.com; required because it differs per deployment.
     * Must be https; plain http is accepted only for localhost, 127.0.0.1, [::1] and the
     * emulator host 10.0.2.2 (see [BaseUrlPolicy]).
     */
    val baseUrl: String,
    val device: DeviceContext,
    val queueStore: QueueStore = InMemoryQueueStore(),
    val keyValueStore: KeyValueStore = InMemoryKeyValueStore(),
    val tokenStore: TokenStore = InMemoryTokenStore(),
    val transport: HttpTransport = HttpUrlConnectionTransport(),
    val scheduler: Scheduler = ExecutorScheduler(),
    val clock: Clock = Clock.SYSTEM,
    val backoff: BackoffPolicy = BackoffPolicy(),
    val callbacks: MsgmcpCallbacks = object : MsgmcpCallbacks {},
    val flushIntervalMs: Long = Limits.FLUSH_INTERVAL_MS,
    val flushAtItems: Int = Limits.FLUSH_AT_ITEMS,
    val libraryVersion: String = MsgmcpCdp.LIBRARY_VERSION,
    /** Opt-in lifecycle, screen and click signals. Requires granted analytics consent. */
    val productAnalytics: Boolean = false,
) {
    init {
        require(PUBLISHABLE_KEY.matches(publishableKey)) { "publishableKey must look like pk_<32 hex>" }
        val baseUrlProblem = BaseUrlPolicy.problem("baseUrl", baseUrl)
        require(baseUrlProblem == null) { baseUrlProblem.orEmpty() }
    }

    /**
     * The per-item context. Every string is cut to the contract's 64 characters because an
     * over-long OS or locale string would otherwise reject every event the app ever sends.
     */
    internal fun contextJson(): JsonValue.Obj {
        fun s(value: String) = JsonValue.Str(truncate(value))
        val app = linkedMapOf<String, JsonValue>("id" to s(device.appId))
        device.appVersion?.let { app["version"] = s(it) }
        val os = linkedMapOf<String, JsonValue>("name" to s("Android"))
        device.osVersion?.let { os["version"] = s(it) }
        return JsonValue.obj(
            "library" to JsonValue.obj("name" to s(LIBRARY_NAME), "version" to s(libraryVersion)),
            "app" to JsonValue.Obj(app),
            "os" to JsonValue.Obj(os),
            "locale" to s(device.locale),
            "timezone" to s(device.timezone),
        )
    }

    companion object {
        const val LIBRARY_NAME = "msgmcp-android"
        private val PUBLISHABLE_KEY = Regex("^pk_[0-9a-f]{32}$")

        private fun truncate(value: String): String {
            val max = Limits.CONTEXT_STRING_MAX_CHARS
            if (ItemValidator.codePoints(value) <= max) return value
            return value.substring(0, value.offsetByCodePoints(0, max))
        }
    }
}
