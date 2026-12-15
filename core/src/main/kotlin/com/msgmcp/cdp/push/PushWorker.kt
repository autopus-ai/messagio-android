package com.msgmcp.cdp.push

import com.msgmcp.cdp.Cancellable
import com.msgmcp.cdp.MsgmcpConfig
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs push network work on the CRM SDK's scheduler: registration first (so a device has its
 * device_id and profile before consent is written to it), then receipts, then consent changes.
 * One timer at a time; a wake-up for an earlier moment replaces a later one. After a retryable
 * failure every step waits out the shared backoff.
 */
internal class PushWorker(private val config: MsgmcpConfig, private val push: MsgmcpPush) {
    private val lock = Any()
    private val running = AtomicBoolean(false)
    private var timer: Cancellable? = null
    private var timerAt = Long.MAX_VALUE
    private var attempt = 0
    private var backoffUntil = 0L

    /** Asks for a run in [delayMs] unless one is already due sooner. */
    fun wake(delayMs: Long) {
        val at = config.clock.nowMs() + Math.max(0, delayMs)
        synchronized(lock) {
            if (timer != null && timerAt <= at) return
            timer?.cancel()
            timerAt = at
            timer = config.scheduler.schedule(Math.max(0, delayMs)) { run() }
        }
    }

    internal fun run() {
        synchronized(lock) {
            timer = null
            timerAt = Long.MAX_VALUE
        }
        if (!running.compareAndSet(false, true)) return
        var next: Long? = null
        try {
            next = step(config.clock.nowMs())
        } finally {
            running.set(false)
            next?.let { wake(it) }
        }
    }

    /** One pass; returns when to run again, or null when nothing is left to send. */
    private fun step(now: Long): Long? {
        if (now < backoffUntil) return backoffUntil - now
        val plan = push.registrationPlan(now)
        if (plan != null) {
            val outcome = push.registrar.send(plan, now)
            push.applyRegistration(plan, outcome)
            when (outcome) {
                is PushRegistrar.Outcome.Retry -> return backoff(now, outcome.retryAfterSeconds)
                is PushRegistrar.Outcome.IdentityRefused, is PushRegistrar.Outcome.EnrollmentRefused -> return 0
                else -> attempt = 0
            }
        }
        val receipts = push.pendingReceipts()
        if (receipts.isNotEmpty()) {
            when (val outcome = push.outbox.sendReceipts(receipts, now)) {
                is PushOutbox.Outcome.Done<*> -> {
                    attempt = 0
                    push.removeReceipts(outcome.done.filterIsInstance<PendingReceipt>())
                }
                is PushOutbox.Outcome.Retry -> return backoff(now, outcome.retryAfterSeconds)
                is PushOutbox.Outcome.IdentityRefused -> Unit
            }
        }
        val consents = push.pendingConsents()
        val identity = push.consentIdentity(now)
        // Consent waits while a registration is outstanding: the device must sit on the profile
        // the item names, or the server rejects it context_invalid.
        if (consents.isNotEmpty() && identity != null && push.registrationPlan(now) == null) {
            when (val outcome = push.outbox.sendConsents(consents, identity, now)) {
                is PushOutbox.Outcome.Done<*> -> {
                    attempt = 0
                    push.removeConsents(outcome.done.filterIsInstance<PendingConsent>())
                }
                is PushOutbox.Outcome.Retry -> return backoff(now, outcome.retryAfterSeconds)
                is PushOutbox.Outcome.IdentityRefused -> {
                    push.forgetIdentityToken()
                    return 0
                }
            }
        }
        // More than one chunk of receipts waits: send the next one right away.
        return if (push.pendingReceipts().isNotEmpty()) 0 else null
    }

    private fun backoff(now: Long, retryAfterSeconds: Long?): Long {
        val delay = config.backoff.delayMs(attempt, retryAfterSeconds)
        attempt++
        backoffUntil = now + delay
        return delay
    }
}
