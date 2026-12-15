package com.msgmcp.cdp

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * RFC 3339 helpers that agree with the JavaScript reference (Date.parse and toISOString), which
 * is what the server's skew rules and the clock-skew vectors are written against.
 */
object Timestamps {
    private val FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** Always millisecond precision with a Z suffix, like Date.prototype.toISOString. */
    fun format(epochMs: Long): String = FORMAT.format(Instant.ofEpochMilli(epochMs))

    /**
     * Returns epoch milliseconds, or null when the text is not a contract timestamp. Day values
     * up to 31 roll over into the next month as V8's Date.parse does, so "02-30" is accepted;
     * the contract only promises the textual pattern.
     */
    fun parse(text: String): Long? {
        val match = Limits.TIMESTAMP.matchEntire(text) ?: return null
        val (year, month, day, hour, minute, second) = match.destructured
        val fraction = match.groupValues[7]
        val h = hour.toInt()
        val millis = if (fraction.isEmpty()) 0 else fraction.substring(1).padEnd(3, '0').toInt()
        if (month.toInt() !in 1..12 || day.toInt() !in 1..31 || minute.toInt() > 59 || second.toInt() > 59) return null
        // ECMAScript allows 24:00:00.000 as the end of a day and nothing else past 23:59.
        if (h > 24 || (h == 24 && (minute.toInt() != 0 || second.toInt() != 0 || millis != 0))) return null
        val start = LocalDateTime.of(year.toInt(), month.toInt(), 1, 0, 0)
        val moment = start.plusDays(day.toLong() - 1).plusHours(h.toLong())
            .plusMinutes(minute.toLong()).plusSeconds(second.toLong())
        return moment.toInstant(ZoneOffset.UTC).toEpochMilli() + millis
    }
}
