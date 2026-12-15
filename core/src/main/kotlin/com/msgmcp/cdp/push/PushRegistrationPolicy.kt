package com.msgmcp.cdp.push

/**
 * What the SDK would register now. [userId] is the user a request would carry (only while the
 * identity token is sendable); [reset] is a logout not yet acknowledged by the server.
 */
data class PushRegistrationSnapshot(
    val token: String,
    val permission: PushPermission,
    val userId: String? = null,
    val reset: Boolean = false,
    val context: Map<String, String> = emptyMap(),
    /** The CRM anonymous id the device would be filed under; null when the caller does not track it. */
    val anonymousId: String? = null,
)

/** The last registration the server answered 200 to. */
data class PushAcknowledgement(
    val token: String,
    val permission: PushPermission,
    val userId: String?,
    val context: Map<String, String>,
    val atMs: Long,
    val deviceId: String?,
    val subscribed: Boolean,
    val anonymousId: String? = null,
)

/**
 * x-sdk-guidance.register_when and x-semantics.token_rotation as a pure function
 * (crm-vectors/push/token-rotation.json, sdk cases).
 */
object PushRegistrationPolicy {
    data class Decision(val send: Boolean, val previousToken: String?)

    fun decide(acknowledged: PushAcknowledgement?, current: PushRegistrationSnapshot, nowMs: Long): Decision {
        if (acknowledged == null) return Decision(true, null)
        val previous = acknowledged.token.takeIf { it != current.token }
        val changed = previous != null ||
            acknowledged.permission != current.permission ||
            acknowledged.userId != current.userId ||
            current.reset ||
            acknowledged.context != current.context ||
            (acknowledged.anonymousId != null && current.anonymousId != null && acknowledged.anonymousId != current.anonymousId)
        val stale = nowMs - acknowledged.atMs >= PushContract.REREGISTER_INTERVAL_MS
        return Decision(changed || stale, previous)
    }
}
