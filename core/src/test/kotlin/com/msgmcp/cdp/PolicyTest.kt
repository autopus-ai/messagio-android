package com.msgmcp.cdp

import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PolicyTest {
    @Test
    fun `retries only 429, 5xx and IO failures`() {
        val policy = BackoffPolicy { 0.0 }
        listOf(429, 500, 502, 503, 599).forEach { assertTrue(policy.isRetryable(it), "$it") }
        listOf(200, 400, 401, 403, 404, 413, 415, 600).forEach { assertFalse(policy.isRetryable(it), "$it") }
        assertTrue(policy.isRetryable(IOException("x")))
        assertTrue(policy.isRetryable(SocketTimeoutException("x")))
        assertFalse(policy.isRetryable(IllegalStateException("x")))
    }

    @Test
    fun `equal jitter doubles per attempt and caps at sixty seconds`() {
        val low = BackoffPolicy { 0.0 }
        val high = BackoffPolicy { 0.999999 }
        assertEquals(listOf(500L, 1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L), (0..7).map { low.delayMs(it) })
        assertEquals(999L, high.delayMs(0))
        assertEquals(59999L, high.delayMs(6))
        assertEquals(59999L, high.delayMs(40))
        assertEquals(1500L, BackoffPolicy { 0.5 }.delayMs(1))
    }

    @Test
    fun `Retry-After raises the delay but never past the cap`() {
        val policy = BackoffPolicy { 0.0 }
        assertEquals(7000L, policy.delayMs(0, 7))
        assertEquals(1000L, policy.delayMs(1, 0))
        assertEquals(60000L, policy.delayMs(0, 3600))
        assertEquals(8000L, policy.delayMs(4, 2))
        assertEquals(12L, BackoffPolicy.parseRetryAfter(" 12 "))
        assertNull(BackoffPolicy.parseRetryAfter("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(BackoffPolicy.parseRetryAfter(null))
    }

    @Test
    fun `timestamps parse like Date parse and format like toISOString`() {
        assertEquals(0L, Timestamps.parse("1970-01-01T00:00:00Z"))
        assertEquals(500L, Timestamps.parse("1970-01-01T00:00:00.5Z"))
        assertEquals(Timestamps.parse("2026-03-02T00:00:00Z"), Timestamps.parse("2026-02-30T00:00:00Z"))
        assertEquals(Timestamps.parse("2026-10-05T00:00:00Z"), Timestamps.parse("2026-10-04T24:00:00Z"))
        listOf("2026-13-01T00:00:00Z", "2026-10-04T24:00:01Z", "2026-10-04T00:60:00Z", "2026-10-04T00:00:00.0000Z", "2026-10-04")
            .forEach { assertNull(Timestamps.parse(it), it) }
        assertEquals("2026-10-04T00:00:00.000Z", Timestamps.format(Timestamps.parse("2026-10-04T00:00:00Z")!!))
    }

    @Test
    fun `too_old matches the thirty day window`() {
        val now = Timestamps.parse("2026-10-04T00:00:00.000Z")!!
        assertFalse(ClockAdjust.isTooOld(now - Limits.PAST_WINDOW_MS, now))
        assertTrue(ClockAdjust.isTooOld(now - Limits.PAST_WINDOW_MS - 1, now))
        assertTrue(ClockAdjust.isTooOld(now - Limits.RAW_PAST_WINDOW_MS - 1, now))
        assertEquals(34L * 86_400_000L, Limits.RAW_PAST_WINDOW_MS)
    }

    @Test
    fun `generated ids are lowercase UUIDv4`() {
        repeat(100) { assertTrue(Limits.ANONYMOUS_ID.matches(MsgmcpCdp.newUuid())) }
    }

    @Test
    fun `identity token inspection refuses malformed tokens`() {
        val good = testToken("u1", exp = 2_000_000_000)
        assertTrue(IdentityToken.inspect(good, 1_900_000_000).sendable)
        val refused = IdentityToken.Inspection(false, null, null)
        assertEquals(refused, IdentityToken.inspect("a.b", 0))
        assertEquals(refused, IdentityToken.inspect(good.substringBeforeLast('.') + ".short", 0))
        assertEquals(refused, IdentityToken.inspect("!!." + good.substringAfter('.'), 0))
    }
}
