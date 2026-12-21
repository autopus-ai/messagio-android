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
    private val lock: Any,
    private val sendableToken: (Long) -> Pair<String, String>?,
    private val forgetToken: () -> Unit,
) {
    private val sender = BatchSender(config)
    private val running = AtomicBoolean(false)
    private var generation = 0L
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

    // A prepared chunk outlives the queue snapshot. A regrant cannot resurrect it.
    fun invalidate() {
        synchronized(lock) {
            generation++
            attempt = 0
            backoffUntil = 0L
        }
    }

    fun stop() {
        synchronized(lock) {
            invalidate()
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
        val epoch = synchronized(lock) {
            if (!active || !running.compareAndSet(false, true)) return
            generation
        }
        var next = config.flushIntervalMs
        try {
            // During backoff the retry delay replaces the regular interval, in either direction.
            val wait = flushOnce(epoch)
            if (wait > 0) next = wait
        } finally {
            running.set(false)
            synchronized(lock) { scheduleNext(if (generation == epoch) next else config.flushIntervalMs) }
        }
    }

    /** Sends what is queued; returns how long the next run must wait (0 for no constraint). */
    private fun flushOnce(epoch: Long): Long {
        val now = config.clock.nowMs()
        synchronized(lock) {
            if (generation != epoch) return 0
            if (now < backoffUntil) return backoffUntil - now
        }
        val token = sendableToken(now)
        val prepared = sender.prepare(queue.snapshot(), token?.first, token?.second, now)
        if (synchronized(lock) { generation != epoch }) return 0
        if (prepared.dropped.isNotEmpty()) {
            queue.update(prepared.dropped.associate { it.first to null })
            prepared.dropped.forEach { (_, code) -> config.callbacks.onError(MsgmcpError(code, "dropped queued item: $code")) }
        }
        for (chunk in prepared.chunks) {
            if (synchronized(lock) { generation != epoch }) return 0
            // Do not hold the client's lock during I/O: reset and withdrawal must remain immediate.
            val outcome = sender.send(chunk)
            synchronized(lock) {
                if (generation != epoch) return 0
                when (outcome) {
                    is BatchSender.Outcome.Accepted -> {
                        attempt = 0
                        queue.update(chunk.entries.associateWith { null })
                    }
                    is BatchSender.Outcome.TokenInvalid -> recoverFromTokenRejection(chunk.entries)
                    is BatchSender.Outcome.Retry -> {
                        val delay = config.backoff.delayMs(attempt, outcome.retryAfterSeconds)
                        attempt++
                        backoffUntil = now + delay
                        return delay
                    }
                    is BatchSender.Outcome.Failed -> queue.update(chunk.entries.associateWith { null })
                }
            }
            // Do not run host callbacks while holding the client lock.
            when (outcome) {
                is BatchSender.Outcome.Accepted -> reportRejections(outcome.rejected)
                is BatchSender.Outcome.TokenInvalid -> {
                    config.callbacks.onError(MsgmcpError("identity_token_invalid", "identity token rejected; items re-queued anonymously"))
                    // Later chunks were cut with the forgotten token; re-prepare on the next run.
                    flushSoon()
                    return 0
                }
                is BatchSender.Outcome.Failed -> {
                    val code = outcome.code ?: "http_${outcome.status}"
                    config.callbacks.onError(MsgmcpError(code, "batch dropped after HTTP ${outcome.status}"))
                }
                is BatchSender.Outcome.Retry -> Unit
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
    }
}
