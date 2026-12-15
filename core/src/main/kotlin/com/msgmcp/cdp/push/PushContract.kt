package com.msgmcp.cdp.push

/**
 * Names and limits copied from contracts/v1/push-client.schema.json (PCL01-PCL04, x-limits,
 * x-sdk-guidance) and the pushpayload Android data keys. The vendored push vectors fail the tests
 * if any of these drift from the contract.
 */
object PushContract {
    const val PATH_DEVICES = "/v1/client/push/devices"
    const val PATH_RECEIPTS = "/v1/client/push/receipts"
    const val PATH_BATCH = "/v1/client/batch"

    const val PLATFORM = "android"
    const val PROVIDER = "fcm"

    /** The Android notification channel used when a push names none. */
    const val DEFAULT_CHANNEL_ID = "msgmcp_default"
    const val UNSUBSCRIBE_ACTION_ID = "msgmcp_unsubscribe"
    const val UNSUBSCRIBE_LABEL = "수신거부"
    const val DEFAULT_WORDING = "광고성 정보 수신 동의 (앱 푸시)"
    const val DEFAULT_SCREEN_ID = "msgmcp.consent.v1"
    /** A consent wording without this word is not advertising consent (KISA). */
    const val REQUIRED_WORDING_TERM = "광고"

    const val MAX_CUSTOMER_BUTTONS = 2
    const val RECEIPTS_MAX_ITEMS = 100
    const val DEVICES_MAX_BODY_BYTES = 16384
    const val RECEIPTS_MAX_BODY_BYTES = 65536
    const val CONTEXT_STRING_MAX_CHARS = 64
    /** x-sdk-guidance.register_when: refresh last_seen_at at least once a day. */
    const val REREGISTER_INTERVAL_MS = 86_400_000L
    /** Receipts kept on the device while offline; the oldest go first beyond this. */
    const val RECEIPT_QUEUE_MAX = 500
    /** Pending consent changes kept until the device has a device_id. */
    const val CONSENT_QUEUE_MAX = 20

    // FCM data keys (apps/api/internal/pushpayload AndroidKey*). Every value is a string.
    const val KEY_VERSION = "msgmcp_v"
    const val KEY_TITLE = "msgmcp_title"
    const val KEY_BODY = "msgmcp_body"
    const val KEY_IMAGE = "msgmcp_image"
    const val KEY_URL = "msgmcp_url"
    const val KEY_DEEP_LINK = "msgmcp_deep_link"
    const val KEY_BUTTONS = "msgmcp_buttons"
    const val KEY_CHANNEL_ID = "msgmcp_channel_id"
    const val KEY_THREAD = "msgmcp_thread"
    const val KEY_RECEIPT_TOKEN = "msgmcp_rt"
    const val KEY_AD = "msgmcp_ad"
    const val KEY_UNSUBSCRIBE_LABEL = "msgmcp_unsubscribe_label"
    const val KEY_UNSUBSCRIBE_URL = "msgmcp_unsubscribe_url"
    const val KEY_DATA = "msgmcp_data"

    val APP_ID = Regex("^pap_[0-9a-f]{32}$")
    val DEVICE_ID = Regex("^pdv_[0-9a-f]{32}$")
    val RECEIPT_TOKEN = Regex("^[A-Za-z0-9._~-]{1,512}$")
    val NATIVE_TOKEN = Regex("^[!-~]{1,4096}$")
    val WEB_ENDPOINT = Regex("^https://[!-~]+$")
    const val WEB_ENDPOINT_MAX_CHARS = 4096
    val P256DH = Regex("^[A-Za-z0-9_-]{87}$")
    val AUTH = Regex("^[A-Za-z0-9_-]{22}$")
    val IDENTITY_TOKEN = Regex("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]{43}$")
    const val IDENTITY_TOKEN_MAX_CHARS = 2048
    val WORDING_HASH = Regex("^[0-9a-f]{64}$")
    val SCREEN_ID = Regex("^[A-Za-z0-9_.:-]{1,64}$")
    /** The console test-device enrollment token (the scanned QR text); opaque to the SDK. */
    val TEST_ENROLLMENT = Regex("^[!-~]{1,1024}$")
}

/** The OS notification permission as the contract names it (x-sdk-guidance.permission_mapping). */
enum class PushPermission(val wire: String) {
    GRANTED("granted"),
    DENIED("denied"),
    PROVISIONAL("provisional"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(value: String?): PushPermission? = values().firstOrNull { it.wire == value }
    }
}

/**
 * What the Android SDK observes about notifications. On Android 13+ POST_NOTIFICATIONS is either
 * granted, refused, or not asked yet; below 13 only the app-level enabled switch exists.
 */
enum class AndroidNotificationState(val osValue: String, val permission: PushPermission) {
    GRANTED("granted", PushPermission.GRANTED),
    REFUSED("refused", PushPermission.DENIED),
    NOT_ASKED("not_asked", PushPermission.UNKNOWN),
    PRE33_ENABLED("pre33_enabled", PushPermission.GRANTED),
    PRE33_DISABLED("pre33_disabled", PushPermission.DENIED);

    companion object {
        fun fromOsValue(value: String): AndroidNotificationState? = values().firstOrNull { it.osValue == value }

        /** Maps the facts an Android caller can read to the observed state. */
        fun observe(sdkInt: Int, granted: Boolean, askedBefore: Boolean): AndroidNotificationState = when {
            sdkInt < 33 -> if (granted) PRE33_ENABLED else PRE33_DISABLED
            granted -> GRANTED
            askedBefore -> REFUSED
            else -> NOT_ASKED
        }
    }
}

/** Receipt kinds an SDK posts to PCL03. */
enum class PushReceiptEvent(val wire: String) {
    DELIVERED("delivered"),
    OPENED("opened"),
    DISMISSED("dismissed");

    companion object {
        fun fromWire(value: String?): PushReceiptEvent? = values().firstOrNull { it.wire == value }
    }
}
