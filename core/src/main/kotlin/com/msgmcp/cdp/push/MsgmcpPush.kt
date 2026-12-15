package com.msgmcp.cdp.push

import com.msgmcp.cdp.IdentityToken
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.MsgmcpError
import com.msgmcp.cdp.Timestamps

/** The answer to a consent change: the result notice(s) to show, or why nothing was recorded. */
data class PushConsentResult(
    val recorded: Boolean,
    /** One processing-result notice per changed kind, e.g. "메시지오 / 2026-10-14 / 앱 푸시 광고 수신 동의 / 처리 완료". */
    val notices: List<String>,
    val wording: PushConsentWording,
    val error: String? = null,
)

/**
 * Push for the msgmcp CRM SDK: device registration (PCL01), delivery receipts (PCL03) and push
 * consent with wording proof (CIG04 identify items). It shares the CRM client's key, transport,
 * scheduler, store and anonymous id; there is no second key. Calls never block on the network.
 *
 * Call [identify] and [reset] here instead of on the CRM client: they forward to it and also move
 * this device between profiles.
 */
class MsgmcpPush(private val cdp: MsgmcpCdp, val pushConfig: PushConfig) {
    private val config = cdp.config
    private val lock = Any()
    private val store = PushStateStore(config.keyValueStore)
    private val http = PushHttp(config)
    internal val registrar = PushRegistrar(config, pushConfig, http)
    internal val outbox = PushOutbox(config, http)
    private var state = store.loadState()
    private var identityToken: String? = null
    private var failedSnapshot: PushRegistrationSnapshot? = null
    private val receipts = ArrayList(store.loadReceipts())
    private val consents = ArrayList(store.loadConsents())
    private val worker = PushWorker(config, this)

    init {
        pushConfig.consentWording?.let { warnIfInvalidWording(PushConsentWording.resolve(it)) }
        worker.wake(0)
    }

    /** The device id the server answered, once registered. */
    val deviceId: String? get() = synchronized(lock) { state.acknowledged?.deviceId }

    /** Whether the last registration was answered as subscribed. */
    val subscribed: Boolean get() = synchronized(lock) { state.acknowledged?.subscribed == true }

    /** The last consent this device set per kind (true granted, false denied); absent when never set. */
    val consent: Map<PushConsentKind, Boolean> get() = synchronized(lock) { state.consent }

    /** Records the FCM registration token (onNewToken or FirebaseMessaging.getToken). */
    fun setToken(token: String) = update { it.copy(token = token) }

    /** Records the OS notification permission; register again whenever it may have changed. */
    fun setPermission(permission: PushPermission) = update { it.copy(permission = permission) }

    /** Identifies the CRM user and moves this device to their profile (identity token required). */
    fun identify(userId: String, identityToken: String, traits: Map<String, Any?> = emptyMap()) {
        cdp.identify(userId, identityToken, traits)
        val inspection = IdentityToken.inspect(identityToken, config.clock.nowMs() / 1000)
        if (!inspection.sendable || inspection.sub != userId) return
        synchronized(lock) { this.identityToken = identityToken }
        update { it.copy(userId = userId, resetPending = false) }
    }

    /** Logout: resets the CRM client and moves this device to the new anonymous profile. */
    fun reset() {
        cdp.reset()
        synchronized(lock) { identityToken = null }
        update { it.copy(userId = null, resetPending = true) }
    }

    /**
     * Enrolls this device as a console test device; [token] is the text of the QR the console shows.
     * It is sent once, as test_enrollment on the next registration even when nothing else changed,
     * and dropped once the server accepts or finally refuses it (kept across retryable failures).
     * A malformed token is not sent: it reports validation_error through onError and returns false.
     */
    fun enrollTestDevice(token: String): Boolean {
        if (!PushContract.TEST_ENROLLMENT.matches(token)) {
            config.callbacks.onError(MsgmcpError("validation_error", "push test enrollment token is malformed"))
            return false
        }
        synchronized(lock) { store.saveTestEnrollment(token) }
        worker.wake(0)
        return true
    }

    /**
     * Records push consent from the app's own screen. [wording] is the text shown; it must contain
     * 광고, otherwise a warning is logged and the default wording is recorded instead.
     */
    fun setPushConsent(
        ad: Boolean? = null,
        night: Boolean? = null,
        wording: String? = pushConfig.consentWording,
        screenId: String = pushConfig.screenId,
    ): PushConsentResult {
        val values = LinkedHashMap<PushConsentKind, Boolean>()
        ad?.let { values[PushConsentKind.PUSH_AD] = it }
        night?.let { values[PushConsentKind.PUSH_NIGHT] = it }
        return record(values, wording, screenId, fromUnsubscribeAction = false)
    }

    /** The 수신거부 action: denies advertising push from the consent screen it opens (DENY only). */
    fun unsubscribeFromAction(): PushConsentResult =
        record(linkedMapOf(PushConsentKind.PUSH_AD to false), pushConfig.consentWording, pushConfig.screenId, true)

    /** Parses an FCM data map; null means it is not a 메시지오 push and belongs to the app. */
    fun parse(data: Map<String, String>): PushNotificationSpec? = PushPayload.parse(data)

    /** Queues a receipt; a null token (a payload without msgmcp_rt) posts nothing. */
    fun recordReceipt(receiptToken: String?, event: PushReceiptEvent) {
        if (receiptToken == null || !PushContract.RECEIPT_TOKEN.matches(receiptToken)) return
        val receipt = PendingReceipt(receiptToken, event, Timestamps.format(config.clock.nowMs()))
        synchronized(lock) {
            if (receipts.any { it.receiptToken == receiptToken && it.event == event }) return
            receipts.add(receipt)
            while (receipts.size > PushContract.RECEIPT_QUEUE_MAX) receipts.removeAt(0)
            store.saveReceipts(receipts)
        }
        worker.wake(config.flushIntervalMs)
    }

    /** Sends what is queued now (still subject to backoff after a failure). */
    fun flush() = worker.wake(0)

    private fun record(
        values: Map<PushConsentKind, Boolean>,
        wording: String?,
        screenId: String,
        fromUnsubscribeAction: Boolean,
    ): PushConsentResult {
        val resolved = PushConsentWording.resolve(wording)
        warnIfInvalidWording(resolved)
        if (values.isEmpty()) return PushConsentResult(false, emptyList(), resolved, "consent_invalid")
        if (!PushContract.SCREEN_ID.matches(screenId)) return PushConsentResult(false, emptyList(), resolved, "context_invalid")
        val now = config.clock.nowMs()
        val pending = PendingConsent(MsgmcpCdp.newUuid(), Timestamps.format(now), values, resolved.hash, screenId, fromUnsubscribeAction)
        synchronized(lock) {
            consents.add(pending)
            while (consents.size > PushContract.CONSENT_QUEUE_MAX) consents.removeAt(0)
            store.saveConsents(consents)
            state = state.copy(consent = state.consent + values)
            store.saveState(state)
        }
        worker.wake(0)
        val notices = values.map { (kind, granted) -> PushConsentNotice.text(pushConfig.senderName, now, kind, granted) }
        return PushConsentResult(true, notices, resolved)
    }

    private fun warnIfInvalidWording(resolved: PushConsentWording) {
        if (resolved.warning) {
            config.callbacks.onWarning(
                "push consent wording must contain 광고; the default wording '${PushContract.DEFAULT_WORDING}' is shown and recorded instead",
            )
        }
    }

    private fun update(change: (PushRegistrationState) -> PushRegistrationState) {
        synchronized(lock) {
            state = change(state)
            store.saveState(state)
        }
        worker.wake(0)
    }

    // ---- Worker access (all called on the scheduler thread) ----

    internal fun registrationPlan(nowMs: Long): PushRegistrar.Plan? = synchronized(lock) {
        val token = state.token ?: return null
        val ack = state.acknowledged
        val sendable = sendableUser(nowMs) != null
        val userId = when {
            state.resetPending -> null
            sendable -> state.userId
            else -> ack?.userId
        }
        val anonymousId = cdp.currentAnonymousId
        val snapshot = PushRegistrationSnapshot(token, state.permission, userId, state.resetPending, registrar.context(), anonymousId)
        // A pending test enrollment is read from the store so any instance's worker sends it, and
        // it forces a registration even when register_when sees no change.
        val enrollment = store.loadTestEnrollment()
        if (snapshot == failedSnapshot && enrollment == null) return null
        val decision = PushRegistrationPolicy.decide(ack, snapshot, nowMs)
        if (!decision.send && enrollment == null) return null
        val identity = if (sendable && !state.resetPending) identityToken else null
        PushRegistrar.Plan(snapshot, decision.previousToken, anonymousId, identity, enrollment)
    }

    internal fun applyRegistration(plan: PushRegistrar.Plan, outcome: PushRegistrar.Outcome) = synchronized(lock) {
        when (outcome) {
            is PushRegistrar.Outcome.Registered -> {
                val ack = outcome.acknowledgement
                val deviceId = ack.deviceId ?: state.acknowledged?.deviceId
                state = state.copy(
                    acknowledged = ack.copy(deviceId = deviceId),
                    resetPending = state.resetPending && !plan.snapshot.reset,
                )
                failedSnapshot = null
                store.saveState(state)
                dropTestEnrollment(plan)
            }
            is PushRegistrar.Outcome.IdentityRefused -> identityToken = null
            is PushRegistrar.Outcome.EnrollmentRefused -> {
                // No final-refusal hold: the worker decides the registration again without the token.
                dropTestEnrollment(plan)
                config.callbacks.onError(MsgmcpError(outcome.code, "push test device enrollment refused: ${outcome.code}"))
            }
            is PushRegistrar.Outcome.Failed -> {
                failedSnapshot = plan.snapshot
                dropTestEnrollment(plan)
                config.callbacks.onError(MsgmcpError(outcome.code, "push device registration failed: ${outcome.code}"))
            }
            is PushRegistrar.Outcome.Retry -> Unit
        }
    }

    // The sent token is answered; a newer one given while the call was in flight stays pending.
    private fun dropTestEnrollment(plan: PushRegistrar.Plan) {
        val sent = plan.testEnrollment ?: return
        if (store.loadTestEnrollment() == sent) store.saveTestEnrollment(null)
    }

    internal fun pendingReceipts(): List<PendingReceipt> = synchronized(lock) { receipts.toList() }

    internal fun removeReceipts(done: List<PendingReceipt>) = synchronized(lock) {
        receipts.removeAll(done.toSet())
        store.saveReceipts(receipts)
    }

    internal fun pendingConsents(): List<PendingConsent> = synchronized(lock) { consents.toList() }

    internal fun removeConsents(done: List<PendingConsent>) = synchronized(lock) {
        consents.removeAll(done.toSet())
        store.saveConsents(consents)
    }

    /** Null until the device is registered: consent is written to the device subject. */
    internal fun consentIdentity(nowMs: Long): PushOutbox.Identity? = synchronized(lock) {
        val deviceId = state.acknowledged?.deviceId ?: return null
        val user = if (state.resetPending) null else sendableUser(nowMs)
        PushOutbox.Identity(deviceId, cdp.currentAnonymousId, user?.first, user?.second)
    }

    internal fun forgetIdentityToken() = synchronized(lock) { identityToken = null }

    // The identified user and their token while the token has more than 30 s to live.
    private fun sendableUser(nowMs: Long): Pair<String, String>? {
        val userId = state.userId ?: return null
        val token = identityToken ?: return null
        val inspection = IdentityToken.inspect(token, nowMs / 1000)
        return if (inspection.sendable && inspection.sub == userId) userId to token else null
    }
}
