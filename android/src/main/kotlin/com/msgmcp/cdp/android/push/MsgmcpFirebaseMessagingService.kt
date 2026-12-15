package com.msgmcp.cdp.android.push

import android.content.Context
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.msgmcp.cdp.push.PushPayload
import com.msgmcp.cdp.push.PushReceiptEvent

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * The SDK's FCM service, declared in the library manifest. An app with its own
 * FirebaseMessagingService removes this one from its merged manifest (tools:node="remove") and
 * calls [MsgmcpPushDelegate] from its own service instead. Subclasses may override
 * [onForeignMessage] for data messages that are not 메시지오 pushes.
 */
open class MsgmcpFirebaseMessagingService : FirebaseMessagingService() {
    // Deprecated in firebase-messaging 25, but it is still the callback FCM uses for every app
    // that has not opted in to installation-id registration (see MsgmcpFirebaseToken).
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        MsgmcpPushDelegate.onNewToken(this, token)
    }

    /** The token callback of installation-id registration (FirebaseMessaging.register). */
    override fun onRegistered(token: String) {
        MsgmcpPushDelegate.onNewToken(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (!MsgmcpPushDelegate.onMessageReceived(this, message)) onForeignMessage(message)
    }

    /** A message without msgmcp_v: it belongs to the app and is passed on untouched. */
    open fun onForeignMessage(message: RemoteMessage) {}
}

/**
 * For apps that keep their own FirebaseMessagingService: forward onMessageReceived here, and the
 * token from onNewToken (or onRegistered, after opting in to FirebaseMessaging.register) to
 * [onNewToken].
 */
object MsgmcpPushDelegate {
    fun onNewToken(context: Context, token: String) {
        MsgmcpPushAndroid.push?.setToken(token)
    }

    /**
     * Draws a 메시지오 push and posts the delivered receipt once it is shown. Returns false for any
     * other message. Pushes are data messages (design D7), except non-ad pushes of an app in
     * `system` display mode, which also carry an FCM notification block. FCM draws
     * those itself only while the app is in the background; in the foreground it hands them here
     * with the same msgmcp_* data, so the SDK draws them and posts `delivered` exactly as for a
     * data message.
     */
    fun onMessageReceived(context: Context, message: RemoteMessage): Boolean = onMessageReceived(context, message.data)

    fun onMessageReceived(context: Context, data: Map<String, String>): Boolean {
        val spec = PushPayload.parse(data) ?: return false
        val push = MsgmcpPushAndroid.push
        MsgmcpPushAndroid.refreshPermission(context)
        if (MsgmcpNotificationBuilder.show(context.applicationContext, spec)) {
            push?.recordReceipt(spec.receiptToken, PushReceiptEvent.DELIVERED)
            // The service may be stopped soon after this returns; the receipt is already persisted.
            push?.flush()
        }
        return true
    }
}
