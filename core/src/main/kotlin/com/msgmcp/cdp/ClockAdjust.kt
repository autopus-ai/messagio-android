package com.msgmcp.cdp

/**
 * The server's clock-skew rule (x-semantics.clock_skew). The SDK runs it with the device clock as
 * both received_at and sent_at to find queued items the server could only reject as too_old, and
 * drops them instead of spending bandwidth on them.
 */
object ClockAdjust {
    enum class Outcome { ACCEPTED, CLAMPED, TOO_OLD }

    data class Result(val outcome: Outcome, val timestampMs: Long?, val clockAdjusted: Boolean)

    fun adjust(receivedAtMs: Long, sentAtMs: Long?, timestampMs: Long): Result {
        var occurred = timestampMs
        var adjusted = false
        if (sentAtMs != null) {
            val offset = receivedAtMs - sentAtMs
            if (Math.abs(offset) > Limits.CLOCK_SKEW_THRESHOLD_MS) {
                occurred += offset
                adjusted = true
            }
        }
        if (occurred < receivedAtMs - Limits.PAST_WINDOW_MS) return Result(Outcome.TOO_OLD, null, adjusted)
        if (occurred > receivedAtMs + Limits.FUTURE_WINDOW_MS) return Result(Outcome.CLAMPED, receivedAtMs, true)
        return Result(Outcome.ACCEPTED, occurred, adjusted)
    }

    /**
     * True when an item stamped at [timestampMs] would be rejected too_old if sent at [nowMs]: the
     * raw 34-day bound, then the skew-corrected 30-day window. The SDK stamps sent_at from the
     * same clock as the item, so the corrected check is the item's age on the device clock.
     */
    fun isTooOld(timestampMs: Long, nowMs: Long): Boolean =
        timestampMs < nowMs - Limits.RAW_PAST_WINDOW_MS ||
            adjust(nowMs, nowMs, timestampMs).outcome == Outcome.TOO_OLD
}
