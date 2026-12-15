package com.msgmcp.cdp.android.push

import android.content.Intent
import android.os.Bundle
import com.msgmcp.cdp.push.PushNotificationSpec
import com.msgmcp.cdp.push.PushPayload
import com.msgmcp.cdp.push.PushReceiptEvent

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Taps on a push the system drew (push app in `system` display mode). FCM draws the
 * notification from its `android.notification` block, so no SDK code ran when it arrived and no
 * `delivered` receipt exists. Its click intent carries `click_action` [ACTION_OPEN] and every FCM
 * data key as a string extra; this rebuilds the data map, posts `opened` with `msgmcp_rt`, and
 * hands back the parsed push so the caller can route the tap.
 */
internal object MsgmcpPushLaunch {
    /** The FCM click_action of a system-drawn push; the trampoline's intent filter matches it. */
    const val ACTION_OPEN = "com.msgmcp.push.OPEN"

    // Set on the intent once its opened receipt is recorded, so a recreated activity (rotation)
    // that reads the same intent again does not post a second receipt.
    private const val EXTRA_HANDLED = "com.msgmcp.push.LAUNCH_HANDLED"
    private const val KEY_PREFIX = "msgmcp_"

    fun handle(intent: Intent?): PushNotificationSpec? {
        if (intent == null) return null
        // Reopening the app from recents replays the original launch intent: not a new tap.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        if (intent.getBooleanExtra(EXTRA_HANDLED, false)) return null
        val spec = PushPayload.parse(dataFromExtras(intent.extras)) ?: return null
        intent.putExtra(EXTRA_HANDLED, true)
        MsgmcpPushAndroid.push?.let { push ->
            push.recordReceipt(spec.receiptToken, PushReceiptEvent.OPENED)
            push.flush()
        }
        return spec
    }

    /** The msgmcp_* string extras of an FCM click intent; google.* and other extras are dropped. */
    fun dataFromExtras(extras: Bundle?): Map<String, String> {
        if (extras == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        extras.keySet().filter { it.startsWith(KEY_PREFIX) }.forEach { key ->
            extras.getString(key)?.let { out[key] = it }
        }
        return out
    }
}
