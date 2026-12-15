package com.msgmcp.cdp.push

import com.msgmcp.cdp.JsonParseException
import com.msgmcp.cdp.JsonValue
import java.util.Locale

/** What a tap on the notification body opens. */
enum class PushTapKind(val wire: String) { APP("app"), LINK("link"), DEEP_LINK("deep_link") }

data class PushTap(val kind: PushTapKind, val target: String?)

/** What an action button opens: a web page, the app's deep link callback, or the SDK consent screen. */
enum class PushActionOpens(val wire: String) { LINK("link"), DEEP_LINK("deep_link"), CONSENT_SCREEN("consent_screen") }

/** One notification action; [receipt] is what a tap posts (null: nothing, as for 수신거부). */
data class PushAction(
    val id: String,
    val label: String,
    val opens: PushActionOpens,
    val target: String?,
    val receipt: PushReceiptEvent?,
)

/**
 * The notification the SDK draws for one 메시지오 push (crm-vectors/push/payload-render.json).
 * Title and body are drawn verbatim: the server already inserted (광고), the sender name and the
 * unsubscribe footer.
 */
data class PushNotificationSpec(
    /** Null when the payload carries no valid receipt token; then no receipt is ever posted. */
    val receiptToken: String?,
    val title: String,
    val body: String,
    /** An https image, or null. */
    val image: String?,
    val ad: Boolean,
    val tap: PushTap,
    /** Customer buttons first (at most 2), then 수신거부 on an advertising push. */
    val actions: List<PushAction>,
    /** The push's custom data (msgmcp_data), handed to the app's link callbacks. */
    val data: Map<String, String>,
    val channelId: String,
    val thread: String?,
    /** The hosted unsubscribe page; Android opens the SDK consent screen instead. */
    val unsubscribeUrl: String?,
)

/**
 * Turns an FCM data map into a [PushNotificationSpec]. A map without msgmcp_v is not a 메시지오
 * push and yields null, so the caller hands it to the app untouched. Unknown keys are ignored.
 */
object PushPayload {
    fun isMsgmcpPush(data: Map<String, String>): Boolean = data.containsKey(PushContract.KEY_VERSION)

    fun parse(data: Map<String, String>): PushNotificationSpec? {
        if (!isMsgmcpPush(data)) return null
        val ad = data[PushContract.KEY_AD] == "1"
        val actions = buttons(data[PushContract.KEY_BUTTONS]).toMutableList()
        if (ad) {
            val label = data[PushContract.KEY_UNSUBSCRIBE_LABEL]?.takeIf { it.isNotEmpty() } ?: PushContract.UNSUBSCRIBE_LABEL
            actions.add(PushAction(PushContract.UNSUBSCRIBE_ACTION_ID, label, PushActionOpens.CONSENT_SCREEN, null, null))
        }
        return PushNotificationSpec(
            receiptToken = data[PushContract.KEY_RECEIPT_TOKEN]?.takeIf { PushContract.RECEIPT_TOKEN.matches(it) },
            title = data[PushContract.KEY_TITLE] ?: "",
            body = data[PushContract.KEY_BODY] ?: "",
            image = data[PushContract.KEY_IMAGE]?.takeIf { it.startsWith("https://") },
            ad = ad,
            tap = tap(data[PushContract.KEY_DEEP_LINK], data[PushContract.KEY_URL]),
            actions = actions,
            data = customData(data[PushContract.KEY_DATA]),
            channelId = data[PushContract.KEY_CHANNEL_ID]?.takeIf { it.isNotEmpty() } ?: PushContract.DEFAULT_CHANNEL_ID,
            thread = data[PushContract.KEY_THREAD]?.takeIf { it.isNotEmpty() },
            unsubscribeUrl = data[PushContract.KEY_UNSUBSCRIBE_URL]?.takeIf { it.isNotEmpty() },
        )
    }

    /** True for an http(s) URL, which opens as a web page; anything else is a deep link. */
    fun isWebUrl(target: String): Boolean {
        val lower = target.lowercase(Locale.ROOT)
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    // deep_link (the app's callback) wins over url; a url that is not http(s) is a deep link too.
    private fun tap(deepLink: String?, url: String?): PushTap = when {
        !deepLink.isNullOrEmpty() -> PushTap(PushTapKind.DEEP_LINK, deepLink)
        !url.isNullOrEmpty() -> PushTap(if (isWebUrl(url)) PushTapKind.LINK else PushTapKind.DEEP_LINK, url)
        else -> PushTap(PushTapKind.APP, null)
    }

    // Reads at most two well-formed buttons, in order; malformed JSON yields none.
    private fun buttons(raw: String?): List<PushAction> {
        val items = (parseJson(raw) as? JsonValue.Arr)?.items ?: return emptyList()
        return items.mapNotNull { entry ->
            val button = entry as? JsonValue.Obj ?: return@mapNotNull null
            val id = button.string("id")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val label = button.string("label")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val url = button.string("url")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val opens = if (isWebUrl(url)) PushActionOpens.LINK else PushActionOpens.DEEP_LINK
            PushAction(id, label, opens, url, PushReceiptEvent.OPENED)
        }.take(PushContract.MAX_CUSTOMER_BUTTONS)
    }

    private fun customData(raw: String?): Map<String, String> {
        val obj = parseJson(raw) as? JsonValue.Obj ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.fields.forEach { (key, value) -> if (value is JsonValue.Str) out[key] = value.value }
        return out
    }

    private fun parseJson(raw: String?): JsonValue? {
        if (raw.isNullOrEmpty()) return null
        return try {
            JsonValue.parse(raw)
        } catch (_: JsonParseException) {
            null
        }
    }
}
