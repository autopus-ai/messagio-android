package com.msgmcp.cdp.push

import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.Limits
import com.msgmcp.cdp.Timestamps

/**
 * Local copies of the PCL01 and PCL03 request checks (push-client.schema.json). The SDK runs them
 * before sending so a request the server could only refuse fails on the device instead; the
 * registration and receipt-batch vectors pin them.
 */
object PushRequestValidator {
    private val registerKeys = setOf(
        "app_id", "platform", "provider", "token", "previous_token", "web_keys", "permission",
        "anonymous_id", "user_id", "identity_token", "reset", "context", "test_enrollment",
    )
    private val requiredRegisterKeys = setOf("app_id", "platform", "provider", "token", "permission", "anonymous_id")
    private val contextKeys = setOf("app_version", "os_version", "sdk_version", "locale", "timezone")
    private val providers = mapOf("ios" to "apns", "android" to "fcm", "web" to "webpush")

    /** PCL01: null when valid, else validation_error or identity_token_required. */
    fun validateRegister(request: JsonValue): String? {
        if (request !is JsonValue.Obj) return VALIDATION
        if (request.fields.keys.any { it !in registerKeys } || !request.fields.keys.containsAll(requiredRegisterKeys)) {
            return VALIDATION
        }
        if (request.string("app_id")?.let { PushContract.APP_ID.matches(it) } != true) return VALIDATION
        val platform = request.string("platform")
        val provider = providers[platform] ?: return VALIDATION
        if (request.string("provider") != provider) return VALIDATION
        val web = platform == "web"
        val token = request.string("token") ?: return VALIDATION
        if (!tokenValid(token, web)) return VALIDATION
        if (request.has("previous_token")) {
            val previous = request.string("previous_token") ?: return VALIDATION
            if (!tokenValid(previous, web) || previous == token) return VALIDATION
        }
        if (web != request.has("web_keys")) return VALIDATION
        if (web && !webKeysValid(request["web_keys"])) return VALIDATION
        if (PushPermission.fromWire(request.string("permission")) == null) return VALIDATION
        if (request.string("anonymous_id")?.let { Limits.ANONYMOUS_ID.matches(it) } != true) return VALIDATION
        if (request.has("user_id") && request.string("user_id")?.let { Limits.USER_ID.matches(it) } != true) return VALIDATION
        if (request.has("identity_token")) {
            val identity = request.string("identity_token") ?: return VALIDATION
            if (identity.length > PushContract.IDENTITY_TOKEN_MAX_CHARS || !PushContract.IDENTITY_TOKEN.matches(identity)) return VALIDATION
            if (!request.has("user_id")) return VALIDATION
        }
        if (request.has("reset") && request["reset"] != JsonValue.Bool(true)) return VALIDATION
        if (request.has("reset") && request.has("user_id")) return VALIDATION
        if (request.has("context") && !contextValid(request["context"])) return VALIDATION
        if (request.has("test_enrollment") && request.string("test_enrollment")?.let { PushContract.TEST_ENROLLMENT.matches(it) } != true) {
            return VALIDATION
        }
        if (request.has("user_id") && !request.has("identity_token")) return "identity_token_required"
        return null
    }

    /** PCL03: null when valid, else validation_error or batch_limit. */
    fun validateReceipts(body: JsonValue): String? {
        if (body !is JsonValue.Obj) return VALIDATION
        if (body.fields.keys.any { it != "receipts" && it != "sent_at" }) return VALIDATION
        if (body.string("sent_at")?.let { Timestamps.parse(it) } == null) return VALIDATION
        val receipts = (body["receipts"] as? JsonValue.Arr)?.items ?: return VALIDATION
        if (receipts.size > PushContract.RECEIPTS_MAX_ITEMS) return "batch_limit"
        if (receipts.isEmpty() || !receipts.all { receiptValid(it) }) return VALIDATION
        return null
    }

    private fun receiptValid(receipt: JsonValue): Boolean {
        if (receipt !is JsonValue.Obj || receipt.fields.size != 3) return false
        val token = receipt.string("receipt_token") ?: return false
        val timestamp = receipt.string("timestamp") ?: return false
        return PushContract.RECEIPT_TOKEN.matches(token) &&
            PushReceiptEvent.fromWire(receipt.string("event")) != null &&
            Timestamps.parse(timestamp) != null
    }

    private fun tokenValid(token: String, web: Boolean): Boolean =
        if (web) token.length <= PushContract.WEB_ENDPOINT_MAX_CHARS && PushContract.WEB_ENDPOINT.matches(token)
        else PushContract.NATIVE_TOKEN.matches(token)

    private fun webKeysValid(value: JsonValue?): Boolean {
        if (value !is JsonValue.Obj || value.fields.keys != setOf("p256dh", "auth")) return false
        return value.string("p256dh")?.let { PushContract.P256DH.matches(it) } == true &&
            value.string("auth")?.let { PushContract.AUTH.matches(it) } == true
    }

    private fun contextValid(value: JsonValue?): Boolean {
        if (value !is JsonValue.Obj) return false
        return value.fields.all { (key, entry) ->
            key in contextKeys && entry is JsonValue.Str &&
                entry.value.codePointCount(0, entry.value.length) <= PushContract.CONTEXT_STRING_MAX_CHARS
        }
    }

    private const val VALIDATION = "validation_error"
}
