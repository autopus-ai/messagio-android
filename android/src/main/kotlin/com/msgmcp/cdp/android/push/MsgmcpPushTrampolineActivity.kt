package com.msgmcp.cdp.android.push

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.app.NotificationManagerCompat
import com.msgmcp.cdp.push.PushActionOpens
import com.msgmcp.cdp.push.PushReceiptEvent
import com.msgmcp.cdp.push.PushTapKind

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Invisible activity behind every notification tap (Android 12+ forbids starting activities from
 * a broadcast trampoline). It posts the opened receipt, then opens what the tap names: a web
 * page, the app's deep link callback (ACTION_VIEW inside the app when no callback takes it), the
 * app itself, or the SDK consent screen for 수신거부, which posts no receipt. It also takes the
 * FCM click intent of a system-drawn push (action `com.msgmcp.push.OPEN`, see [MsgmcpPushLaunch]).
 */
class MsgmcpPushTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent) {
        if (intent.action == MsgmcpPushLaunch.ACTION_OPEN) {
            // A tap on a push the system drew (`system` display mode): FCM already cancelled the
            // notification, and the push data arrives as string extras instead of our own extras.
            val spec = MsgmcpPushLaunch.handle(intent) ?: return openApp()
            route(spec.tap.kind.wire, spec.tap.target, spec.data)
            return
        }
        val opens = intent.getStringExtra(EXTRA_OPENS)
        val target = intent.getStringExtra(EXTRA_TARGET)
        NotificationManagerCompat.from(this).cancel(intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0))
        if (opens == PushActionOpens.CONSENT_SCREEN.wire) {
            startActivity(MsgmcpConsentActivity.intent(this, fromUnsubscribeAction = true))
            return
        }
        MsgmcpPushAndroid.push?.let { push ->
            push.recordReceipt(intent.getStringExtra(EXTRA_RECEIPT_TOKEN), PushReceiptEvent.OPENED)
            push.flush()
        }
        route(opens, target, dataMap(intent.getBundleExtra(EXTRA_DATA)))
    }

    private fun route(opens: String?, target: String?, data: Map<String, String>) {
        when {
            target == null || opens == PushTapKind.APP.wire -> openApp()
            opens == PushTapKind.LINK.wire -> openView(target, inApp = false)
            else -> {
                val handled = MsgmcpPushAndroid.deepLinkHandler?.onDeepLink(this, target, data) == true
                if (!handled) openView(target, inApp = true)
            }
        }
    }

    private fun openView(target: String, inApp: Boolean) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // A deep link stays inside this app, so a custom scheme can never hand the tap to another app.
        if (inApp) view.setPackage(packageName)
        try {
            startActivity(view)
        } catch (_: ActivityNotFoundException) {
            openApp()
        }
    }

    private fun openApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        }
    }

    companion object {
        const val EXTRA_NOTIFICATION_ID = "com.msgmcp.push.NOTIFICATION_ID"
        const val EXTRA_OPENS = "com.msgmcp.push.OPENS"
        const val EXTRA_TARGET = "com.msgmcp.push.TARGET"
        const val EXTRA_ACTION_ID = "com.msgmcp.push.ACTION_ID"
        const val EXTRA_RECEIPT_TOKEN = "com.msgmcp.push.RECEIPT_TOKEN"
        const val EXTRA_DATA = "com.msgmcp.push.DATA"

        // The custom data travels as a Bundle of strings: reading a Serializable extra back is
        // deprecated (and type-unsafe) on API 33+, while getBundleExtra is not.
        internal fun dataBundle(data: Map<String, String>): Bundle =
            Bundle(data.size).apply { data.forEach { (key, value) -> putString(key, value) } }

        internal fun dataMap(bundle: Bundle?): Map<String, String> {
            if (bundle == null) return emptyMap()
            val out = LinkedHashMap<String, String>()
            bundle.keySet().forEach { key -> bundle.getString(key)?.let { out[key] = it } }
            return out
        }
    }
}

/** Posts the dismissed receipt when the user swipes a 메시지오 notification away. */
class MsgmcpPushDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val push = MsgmcpPushAndroid.push ?: return
        push.recordReceipt(intent.getStringExtra(MsgmcpPushTrampolineActivity.EXTRA_RECEIPT_TOKEN), PushReceiptEvent.DISMISSED)
        push.flush()
    }
}
