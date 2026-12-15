package com.msgmcp.cdp.push

import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.MsgmcpConfig

/** Push settings of one app, next to the CRM SDK's [MsgmcpConfig]. */
class PushConfig(
    /** The push app (pap_ followed by 32 hex characters) from the console. */
    val appId: String,
    /** The sender's 명칭, shown in the consent result notice. */
    val senderName: String,
    /** The consent screen wording; it must contain 광고, or the default is shown and recorded instead. */
    val consentWording: String? = null,
    val screenId: String = PushContract.DEFAULT_SCREEN_ID,
    val sdkVersion: String = com.msgmcp.cdp.MsgmcpCdp.LIBRARY_VERSION,
) {
    init {
        require(PushContract.APP_ID.matches(appId)) { "appId must look like pap_<32 hex>" }
        require(senderName.isNotBlank()) { "senderName is required for the consent result notice" }
        require(PushContract.SCREEN_ID.matches(screenId)) { "screenId must match [A-Za-z0-9_.:-]{1,64}" }
    }
}

/**
 * Builds and sends PCL01 registrations. It holds no device state: the caller passes a snapshot and
 * applies the outcome under its own lock, so a token or identity change that lands while a request
 * is in flight is simply registered on the next run.
 */
internal class PushRegistrar(
    private val config: MsgmcpConfig,
    private val push: PushConfig,
    private val http: PushHttp,
) {
    /** What one PCL01 call would carry. [identityToken] is set only with a sendable user. */
    class Plan(
        val snapshot: PushRegistrationSnapshot,
        val previousToken: String?,
        val anonymousId: String,
        val identityToken: String?,
        /** A pending console test-device enrollment token, sent once as test_enrollment. */
        val testEnrollment: String? = null,
    )

    sealed class Outcome {
        class Registered(val acknowledgement: PushAcknowledgement) : Outcome()
        /** The identity token was refused: forget it and register again anonymously. */
        object IdentityRefused : Outcome()
        /** Only the test enrollment was refused: drop it and decide the registration again without it. */
        class EnrollmentRefused(val code: String) : Outcome()
        class Retry(val retryAfterSeconds: Long?) : Outcome()
        class Failed(val code: String) : Outcome()
    }

    /** The device context PCL01 records, every string cut to the contract's 64 characters. */
    fun context(): Map<String, String> {
        val device = config.device
        val values = linkedMapOf(
            "app_version" to device.appVersion,
            "os_version" to device.osVersion,
            "sdk_version" to push.sdkVersion,
            "locale" to device.locale,
            "timezone" to device.timezone,
        )
        return values.entries.mapNotNull { (key, value) -> value?.takeIf { it.isNotEmpty() }?.let { key to truncate(it) } }.toMap()
    }

    fun request(plan: Plan): JsonValue.Obj {
        val snapshot = plan.snapshot
        val fields = linkedMapOf<String, JsonValue>(
            "app_id" to JsonValue.Str(push.appId),
            "platform" to JsonValue.Str(PushContract.PLATFORM),
            "provider" to JsonValue.Str(PushContract.PROVIDER),
            "token" to JsonValue.Str(snapshot.token),
        )
        plan.previousToken?.let { fields["previous_token"] = JsonValue.Str(it) }
        fields["permission"] = JsonValue.Str(snapshot.permission.wire)
        fields["anonymous_id"] = JsonValue.Str(plan.anonymousId)
        if (snapshot.reset) {
            fields["reset"] = JsonValue.Bool(true)
        } else if (plan.identityToken != null && snapshot.userId != null) {
            fields["user_id"] = JsonValue.Str(snapshot.userId)
            fields["identity_token"] = JsonValue.Str(plan.identityToken)
        }
        if (snapshot.context.isNotEmpty()) fields["context"] = JsonValue.Obj(snapshot.context.mapValues { JsonValue.Str(it.value) })
        plan.testEnrollment?.let { fields["test_enrollment"] = JsonValue.Str(it) }
        return JsonValue.Obj(fields)
    }

    fun send(plan: Plan, nowMs: Long): Outcome {
        val body = request(plan)
        PushRequestValidator.validateRegister(body)?.let { return Outcome.Failed(it) }
        if (body.byteSize() > PushContract.DEVICES_MAX_BODY_BYTES) return Outcome.Failed("payload_too_large")
        return when (val result = http.post(PushContract.PATH_DEVICES, body.encode())) {
            is PushHttp.Result.Ok -> {
                val deviceId = result.body?.string("device_id")?.takeIf { PushContract.DEVICE_ID.matches(it) }
                val subscribed = result.body?.get("subscribed") == JsonValue.Bool(true)
                val snapshot = plan.snapshot
                Outcome.Registered(
                    PushAcknowledgement(
                        token = snapshot.token,
                        permission = snapshot.permission,
                        // A reset lands the device on an anonymous profile.
                        userId = if (snapshot.reset) null else snapshot.userId,
                        context = snapshot.context,
                        atMs = nowMs,
                        deviceId = deviceId,
                        subscribed = subscribed,
                        anonymousId = plan.anonymousId,
                    ),
                )
            }
            is PushHttp.Result.Retry -> Outcome.Retry(result.retryAfterSeconds)
            is PushHttp.Result.Failed -> when (result.code) {
                "identity_token_invalid", "identity_token_required" ->
                    if (plan.identityToken != null) Outcome.IdentityRefused else Outcome.Failed(result.code)
                "test_enrollment_invalid", "test_device_limit" ->
                    if (plan.testEnrollment != null) Outcome.EnrollmentRefused(result.code) else Outcome.Failed(result.code)
                else -> Outcome.Failed(result.code ?: "http_${result.status}")
            }
        }
    }

    private fun truncate(value: String): String {
        val max = PushContract.CONTEXT_STRING_MAX_CHARS
        if (value.codePointCount(0, value.length) <= max) return value
        return value.substring(0, value.offsetByCodePoints(0, max))
    }
}
