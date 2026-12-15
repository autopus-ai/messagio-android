package com.msgmcp.cdp.android.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.push.MsgmcpPush
import com.msgmcp.cdp.push.PushConfig
import com.msgmcp.cdp.push.PushContract
import com.msgmcp.cdp.push.PushNotificationSpec

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/** Called for a deep link tap (body or button). Return false to let the SDK open it with ACTION_VIEW. */
fun interface MsgmcpDeepLinkHandler {
    fun onDeepLink(context: Context, link: String, data: Map<String, String>): Boolean
}

/**
 * Wires [MsgmcpPush] to Android: the default notification channel, the FCM token, the
 * notification permission on every foreground, and a flush when the app goes to the background.
 * Call [install] once from Application.onCreate, after creating the CRM client; the messaging
 * service, the tap trampoline and the consent screen find the client here.
 */
object MsgmcpPushAndroid {
    @Volatile
    var push: MsgmcpPush? = null
        private set

    @Volatile
    internal var smallIcon: Int = android.R.drawable.ic_dialog_info
        private set

    @Volatile
    internal var deepLinkHandler: MsgmcpDeepLinkHandler? = null
        private set

    /**
     * [smallIcon] is the status-bar icon (a monochrome drawable of the app). [defaultChannelName]
     * is what the user sees in system settings for the msgmcp_default channel. Set [fetchToken]
     * false when the app already forwards FCM tokens itself through [MsgmcpPush.setToken].
     */
    fun install(
        context: Context,
        cdp: MsgmcpCdp,
        config: PushConfig,
        smallIcon: Int,
        deepLinkHandler: MsgmcpDeepLinkHandler? = null,
        defaultChannelName: String = "알림",
        fetchToken: Boolean = true,
    ): MsgmcpPush {
        val app = context.applicationContext
        this.smallIcon = smallIcon
        this.deepLinkHandler = deepLinkHandler
        ensureDefaultChannel(app, defaultChannelName)
        val client = MsgmcpPush(cdp, config)
        push = client
        refreshPermission(app)
        if (fetchToken) MsgmcpFirebaseToken.fetch(app) { token -> client.setToken(token) }
        // addObserver must run on the main thread; Application.onCreate already does.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            // The user may have changed the permission in system settings while away.
            override fun onStart(owner: LifecycleOwner) {
                refreshPermission(app)
            }

            override fun onStop(owner: LifecycleOwner) {
                client.flush()
            }
        })
        return client
    }

    /** Points the SDK's services and activities at [client] without Firebase or lifecycle wiring (tests). */
    @VisibleForTesting
    internal fun attach(client: MsgmcpPush?, smallIcon: Int = android.R.drawable.ic_dialog_info, deepLinkHandler: MsgmcpDeepLinkHandler? = null) {
        this.smallIcon = smallIcon
        this.deepLinkHandler = deepLinkHandler
        push = client
    }

    /**
     * For an app that handles the `com.msgmcp.push.OPEN` click of a system-drawn push in its own
     * activity (instead of the SDK trampoline), or that receives push data in its launch intent:
     * call this from onCreate and onNewIntent. It posts the `opened` receipt once per intent and
     * returns the push so the app routes [PushNotificationSpec.tap] itself; null when the intent
     * is not a 메시지오 push, was already handled, or was replayed from recents.
     */
    fun handleLaunchIntent(intent: Intent?): PushNotificationSpec? = MsgmcpPushLaunch.handle(intent)

    /** Re-reads the notification permission and registers again if it changed. */
    fun refreshPermission(context: Context) {
        push?.setPermission(MsgmcpPushPermission.state(context).permission)
    }

    // Runs from install (Application.onCreate), before FCM can draw a system-mode push that names
    // msgmcp_default; without the channel the system would fall back to FCM's miscellaneous one.
    internal fun ensureDefaultChannel(context: Context, name: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(PushContract.DEFAULT_CHANNEL_ID) != null) return
        val channel = NotificationChannel(PushContract.DEFAULT_CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT)
        manager.createNotificationChannel(channel)
    }
}
