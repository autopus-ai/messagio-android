package com.msgmcp.cdp.push

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The two push consents an SDK may change (crm-ingest consent.push_ad and consent.push_night). */
enum class PushConsentKind(val wire: String) { PUSH_AD("push_ad"), PUSH_NIGHT("push_night") }

/** The wording a consent screen shows and hashes as proof (push-client x-semantics.wording). */
data class PushConsentWording(
    val effective: String,
    /** Lowercase hex SHA-256 of the UTF-8 bytes of [effective]. */
    val hash: String,
    /** True when the configured wording lacked 광고 and the default replaced it. */
    val warning: Boolean,
) {
    companion object {
        /**
         * A configured wording must contain 광고 (KISA: "혜택 알림 동의" is not advertising consent);
         * one without it is replaced by the default, so it is never recorded as consent.
         */
        fun resolve(configured: String?): PushConsentWording {
            val warning = configured != null && !configured.contains(PushContract.REQUIRED_WORDING_TERM)
            val effective = if (configured == null || warning) PushContract.DEFAULT_WORDING else configured
            return PushConsentWording(effective, sha256Hex(effective), warning)
        }

        fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }
}

/**
 * The processing-result notice (시행령 제62조의2) the consent UI shows after a change:
 * "<sender> / <YYYY-MM-DD in KST> / 앱 푸시 (야간 )광고 수신 동의|거부 / 처리 완료".
 */
object PushConsentNotice {
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd")

    fun text(sender: String, date: String, kind: PushConsentKind, granted: Boolean): String {
        val subject = if (kind == PushConsentKind.PUSH_NIGHT) "앱 푸시 야간 광고 수신" else "앱 푸시 광고 수신"
        val verdict = if (granted) "동의" else "거부"
        return "$sender / $date / $subject $verdict / 처리 완료"
    }

    fun text(sender: String, epochMs: Long, kind: PushConsentKind, granted: Boolean): String =
        text(sender, kstDate(epochMs), kind, granted)

    /** The date the law reads: Korea time, whatever the device timezone. */
    fun kstDate(epochMs: Long): String = DATE.format(Instant.ofEpochMilli(epochMs).atZone(KST))
}
