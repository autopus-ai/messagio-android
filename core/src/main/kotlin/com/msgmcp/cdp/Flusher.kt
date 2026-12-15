package com.msgmcp.cdp

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drives sending: a periodic timer, immediate flushes when the queue reaches the threshold, and
 * backoff after retryable failures. Every run happens on the scheduler, and [running] guards
 * against overlap if a host supplies a multi-threaded scheduler.
 */
internal class Flusher(
    private val config: MsgmcpConfig,
    private val queue: EventQueue,
    private val sendableToken: (Long) -> Pair<String, String>?,
    private val forgetToken: () -> Unit,
) {
    private val sender = BatchSender(config)
    private val running = AtomicBoolean(false)
    private val lock = Any()
    private var active = false
    private var timer: Cancellable? = null
    private var attempt = 0
    private var backoffUntil = 0L
    private val quietReported = HashSet<String>()

    fun start() {
        synchronized(lock) {
            if (active) return
            active = true
        }
        if (queue.size() >= config.flushAtItems) flushSoon() else scheduleNext(config.flushIntervalMs)
    }

    fun stop() {
        synchronized(lock) {
            active = false
            timer?.cancel()
            timer = null
        }
    }

    fun flushSoon() {
        config.scheduler.schedule(0) { run() }
    }

    private fun scheduleNext(delayMs: Long) {
        synchronized(lock) {
            if (!active) return
            timer?.cancel()
            timer = config.scheduler.schedule(delayMs) { run() }
        }
    }

    internal fun run() {
        if (!synchronized(lock) { active } || !running.compareAndSet(false, true)) return
        var next = config.flushIntervalMs
        try {
            // During backoff the retry delay replaces the regular interval, in either direction.
            val wait = flushOnce()
            if (wait > 0) next = wait
        } finally {
            running.set(false)
            scheduleNext(next)
        }
    }

    /** Sends what is queued; returns how long the next run must wait (0 for no constraint). */
    private fun flushOnce(): Long {
        val now = config.clock.nowMs()
        if (now < backoffUntil) return backoffUntil - now
        val token = sendableToken(now)
        val prepared = sender.prepare(queue.snapshot(), token?.first, token?.second, now)
        if (prepared.dropped.isNotEmpty()) {
            queue.update(prepared.dropped.associate { it.first to null })
            prepared.dropped.forEach { (_, code) -> config.callbacks.onError(MsgmcpError(code, "dropped queued item: $code")) }
        }
        for (chunk in prepared.chunks) {
            if (!synchronized(lock) { active }) return 0
            when (val outcome = sender.send(chunk)) {
                is BatchSender.Outcome.Accepted -> {
                    attempt = 0
                    queue.update(chunk.entries.associateWith { null })
                    reportRejections(outcome.rejected)
                }
                is BatchSender.Outcome.TokenInvalid -> {
                    recoverFromTokenRejection(chunk.entries)
                    // Later chunks were cut with the forgotten token; re-prepare on the next run.
                    flushSoon()
                    return 0
                }
                is BatchSender.Outcome.Retry -> {
                    val delay = config.backoff.delayMs(attempt, outcome.retryAfterSeconds)
                    attempt++
                    backoffUntil = now + delay
                    return delay
                }
                is BatchSender.Outcome.Failed -> {
                    queue.update(chunk.entries.associateWith { null })
                    val code = outcome.code ?: "http_${outcome.status}"
                    config.callbacks.onError(MsgmcpError(code, "batch dropped after HTTP ${outcome.status}"))
                }
            }
        }
        return 0
    }

    // Rejected items already left the queue and are never retried. Quiet codes go to onDebug
    // once per code; anything else is an error the app should see.
    private fun reportRejections(codes: List<String>) {
        for (code in codes) {
            if (code !in Limits.QUIET_REJECTIONS) {
                config.callbacks.onError(MsgmcpError(code, "server rejected item: $code"))
            } else if (synchronized(lock) { quietReported.add(code) }) {
                config.callbacks.onDebug("server dropped an item ($code); later ones are not reported")
            }
        }
    }

    // x-sdk-guidance.identity_token_rejected: forget the token, strip user_id and traits, and
    // re-queue each item once. An item that is rejected again after that is dropped.
    private fun recoverFromTokenRejection(entries: List<QueueEntry>) {
        forgetToken()
        val changes = entries.associateWith { entry ->
            if (entry.requeued) null else QueueEntry(entry.item.without("user_id", "traits"), requeued = true)
        }
        queue.update(changes)
        config.callbacks.onError(MsgmcpError("identity_token_invalid", "identity token rejected; items re-queued anonymously"))
    }
}
