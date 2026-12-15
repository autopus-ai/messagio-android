package com.msgmcp.cdp

import java.io.IOException

/**
 * Retry policy from x-sdk-guidance: retry a time-bound 429, 5xx and network failures; every
 * other status, and 429 profile_cap_reached, drops the batch. Delays use equal jitter so a fleet of devices that failed together does not
 * retry together, while each device still waits at least half the nominal delay.
 */
class BackoffPolicy(private val random: () -> Double = { Math.random() }) {

    fun isRetryable(status: Int): Boolean = status == 429 || status in 500..599

    /**
     * Like [isRetryable] for a status, but a 429 for a cap no amount of waiting lifts
     * (profile_cap_reached) is final.
     */
    fun isRetryable(status: Int, code: String?): Boolean =
        if (status == 429) code != "profile_cap_reached" else isRetryable(status)

    fun isRetryable(error: Throwable): Boolean = error is IOException

    /**
     * Delay before retry number [attempt] (0 for the first retry). [retryAfterSeconds] comes from
     * a Retry-After header and raises the delay to at least its value; the cap still applies so a
     * misbehaving proxy cannot park the queue for hours.
     */
    fun delayMs(attempt: Int, retryAfterSeconds: Long? = null): Long {
        val exponent = attempt.coerceIn(0, 16)
        val nominal = Math.min(Limits.BACKOFF_MAX_MS, Limits.BACKOFF_BASE_MS shl exponent)
        val jittered = nominal / 2 + (random() * nominal / 2).toLong()
        val floor = retryAfterSeconds?.takeIf { it > 0 }?.let { Math.min(it, Limits.BACKOFF_MAX_MS / 1000) * 1000 } ?: 0
        return Math.min(Limits.BACKOFF_MAX_MS, Math.max(jittered, floor))
    }

    companion object {
        /** Parses the whole-seconds form the server sends; HTTP-date values are ignored. */
        fun parseRetryAfter(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
    }
}
