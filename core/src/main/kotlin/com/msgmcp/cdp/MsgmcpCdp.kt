package com.msgmcp.cdp

import java.util.Locale
import java.util.UUID

/**
 * The msgmcp CRM client for apps. Calls never block on the network: items are validated,
 * queued, and sent in batches on the [Scheduler] every flush interval or once enough items wait.
 *
 * Analytics consent starts pending: items are buffered in memory only and nothing is persisted
 * or sent until [setConsent] is called. Granting persists the queue and starts sending; denying
 * drops everything queued.
 */
class MsgmcpCdp(internal val config: MsgmcpConfig) {
    enum class Consent { PENDING, GRANTED, DENIED }

    private val lock = Any()
    private val queue = EventQueue(config.queueStore)
    private val flusher = Flusher(config, queue, lock, ::sendableToken, ::forgetToken)
    private var product = ProductSession()
    private var consent: Consent
    private var anonymousId: String
    private var token: String?

    init {
        val kv = config.keyValueStore
        consent = when (kv.get(KEY_CONSENT)) {
            "granted" -> Consent.GRANTED
            "denied" -> Consent.DENIED
            else -> Consent.PENDING
        }
        // The anonymous id is persisted only after a grant, so a stored one implies consent.
        anonymousId = kv.get(KEY_ANONYMOUS_ID)?.takeIf { consent == Consent.GRANTED } ?: newAnonymousId()
        token = config.tokenStore.load()?.takeIf { consent == Consent.GRANTED }
        if (consent == Consent.GRANTED) {
            queue.makeDurable()
            flusher.start()
        }
    }

    val consentState: Consent get() = synchronized(lock) { consent }

    val currentAnonymousId: String get() = synchronized(lock) { anonymousId }

    /** Items waiting to be sent. */
    internal val queuedCount: Int get() = queue.size()

    /** Signal foreground entry. The Android wrapper does this automatically. */
    fun appOpened() = productSignal(ProductSignal.OPENED)

    /** Signal background entry, before the host flushes its queue. */
    fun appBackgrounded() = productSignal(ProductSignal.BACKGROUNDED)

    /** Pass a stable route slug defined by the app, never a URL or a screen title. */
    fun screenViewed(key: String) = productSignal(ProductSignal.SCREEN, key)

    /** Pass a stable control slug defined by the app, never user-entered or visible text. */
    fun elementClicked(key: String) = productSignal(ProductSignal.CLICK, key)

    private fun productSignal(signal: ProductSignal, key: String = "") {
        synchronized(lock) {
            if (!config.productAnalytics || consent != Consent.GRANTED) return
            product.record(signal, key, config.clock.nowMs(), ::track)
        }
    }

    /** Queues a track event. Invalid input is dropped and reported through the callbacks. */
    fun track(event: String, properties: Map<String, Any?> = emptyMap()) {
        if (ItemValidator.piiHint(event)) warnPii("event name '$event'")
        val props = JsonValue.from(properties) as? JsonValue.Obj
        if (props == null) return reject("properties_invalid", event)
        piiKeys(props).forEach { warnPii("property key '$it'") }
        enqueue("track", event) { fields ->
            fields["event"] = JsonValue.Str(event)
            if (props.fields.isNotEmpty()) fields["properties"] = props
        }
    }

    /**
     * Ties this device to [userId]. [identityToken] is the HS256 token the app's backend issued
     * for that user; without a valid, unexpired token for the same subject the user id is never
     * sent, because the publishable key alone cannot prove who the user is.
     */
    fun identify(userId: String, identityToken: String, traits: Map<String, Any?> = emptyMap()) {
        val inspection = IdentityToken.inspect(identityToken, config.clock.nowMs() / 1000)
        when {
            inspection.sub == null -> return reject("identity_token_malformed", "identify")
            inspection.sub != userId -> return reject("identity_token_subject_mismatch", "identify")
            !inspection.sendable -> return reject("identity_token_expired", "identify")
        }
        val traitJson = JsonValue.from(traits) as? JsonValue.Obj ?: return reject("traits_invalid", "identify")
        synchronized(lock) {
            token = identityToken
            if (consent == Consent.GRANTED) config.tokenStore.save(identityToken)
        }
        enqueue("identify", "identify") { fields ->
            if (traitJson.fields.isNotEmpty()) fields["traits"] = traitJson
        }
    }

    fun setConsent(analytics: Boolean) {
        val kv = config.keyValueStore
        synchronized(lock) {
            if (analytics) {
                consent = Consent.GRANTED
                kv.put(KEY_CONSENT, "granted")
                kv.put(KEY_ANONYMOUS_ID, anonymousId)
                token?.let { config.tokenStore.save(it) }
                queue.makeDurable()
            } else {
                product = ProductSession()
                consent = Consent.DENIED
                kv.put(KEY_CONSENT, "denied")
                kv.remove(KEY_ANONYMOUS_ID)
                config.tokenStore.clear()
                queue.clear()
                flusher.stop()
            }
        }
        if (analytics) {
            // Recording the grant on the profile lets the server honour it for this device.
            enqueue("identify", "consent") { it["consent"] = JsonValue.obj("analytics" to JsonValue.Str("GRANTED")) }
            flusher.start()
        }
    }

    /** Requests an immediate send (still subject to backoff after a failure). */
    fun flush() {
        if (consentState == Consent.GRANTED) flusher.flushSoon()
    }

    /**
     * Forgets the signed-in user (call on logout): the token is dropped, a new anonymous id
     * starts a new device identity and the queue is cleared in memory and on disk, matching the
     * other msgmcp SDKs (contracts/v1/crm-vectors/reset.json). Consent is kept.
     */
    fun reset() {
        synchronized(lock) {
            flusher.invalidate()
            product = ProductSession()
            token = null
            config.tokenStore.clear()
            anonymousId = newAnonymousId()
            if (consent == Consent.GRANTED) config.keyValueStore.put(KEY_ANONYMOUS_ID, anonymousId)
            // Queued items belong to the signed-out user; a restart must not send them either.
            queue.clear(keepDurable = true)
        }
    }

    private fun enqueue(type: String, label: String, fill: (MutableMap<String, JsonValue>) -> Unit) {
        val now = config.clock.nowMs()
        // Queueing under the lock keeps a concurrent setConsent(false) from racing an item past
        // the denial's queue wipe.
        synchronized(lock) {
            if (consent == Consent.DENIED) return
            val sub = sendableToken(now)?.second
            val fields = linkedMapOf<String, JsonValue>(
                "type" to JsonValue.Str(type),
                "event_id" to JsonValue.Str(newUuid()),
                "anonymous_id" to JsonValue.Str(anonymousId),
                "timestamp" to JsonValue.Str(Timestamps.format(now)),
            )
            sub?.let { fields["user_id"] = JsonValue.Str(it) }
            fill(fields)
            fields["context"] = config.contextJson()
            val item = JsonValue.Obj(fields)
            ItemValidator.validate(item, ItemValidator.Mode.CLIENT, hasIdentityToken = sub != null)
                ?.let { code -> return reject(code, label) }
            queue.add(QueueEntry(item))
        }
        if (consentState == Consent.GRANTED && queue.size() >= config.flushAtItems) flusher.flushSoon()
    }

    // Returns the token and its subject only while the token has more than 30 s to live.
    private fun sendableToken(nowMs: Long): Pair<String, String>? = synchronized(lock) {
        val current = token ?: return null
        val inspection = IdentityToken.inspect(current, nowMs / 1000)
        if (inspection.sendable && inspection.sub != null) current to inspection.sub else null
    }

    private fun forgetToken() {
        synchronized(lock) {
            token = null
            config.tokenStore.clear()
        }
    }

    private fun reject(code: String, label: String) {
        config.callbacks.onError(MsgmcpError(code, "dropped $label: $code"))
    }

    private fun warnPii(what: String) {
        config.callbacks.onWarning("$what looks like personal data; send ids, not contact details")
    }

    private fun piiKeys(obj: JsonValue.Obj): List<String> = obj.fields.flatMap { (key, value) ->
        val nested = when (value) {
            is JsonValue.Obj -> piiKeys(value)
            is JsonValue.Arr -> value.items.filterIsInstance<JsonValue.Obj>().flatMap { piiKeys(it) }
            else -> emptyList()
        }
        (if (ItemValidator.piiHint(key)) listOf(key) else emptyList()) + nested
    }

    private fun newAnonymousId(): String = newUuid()

    companion object {
        /**
         * A lowercase UUIDv4, the only event id the client route accepts (anything else is
         * invalid_event_id). randomUUID is version 4 and toString is lowercase on every JVM and
         * Android release; the explicit lowercase keeps that true for any future runtime.
         */
        internal fun newUuid(): String = UUID.randomUUID().toString().lowercase(Locale.ROOT)

        const val LIBRARY_VERSION = "0.1.0"
        internal const val KEY_CONSENT = "msgmcp.consent_analytics"
        internal const val KEY_ANONYMOUS_ID = "msgmcp.anonymous_id"
    }
}
