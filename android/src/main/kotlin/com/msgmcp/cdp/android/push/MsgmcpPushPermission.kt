package com.msgmcp.cdp.android.push

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.msgmcp.cdp.push.AndroidNotificationState

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * The Android 13 POST_NOTIFICATIONS helper. OS permission is not advertising consent (KISA Q&A
 * 02-03): this only decides whether notifications can be shown; ad consent is
 * [MsgmcpConsentActivity] or MsgmcpPush.setPushConsent.
 */
object MsgmcpPushPermission {
    const val PERMISSION = "android.permission.POST_NOTIFICATIONS"
    const val DEFAULT_REQUEST_CODE = 0x6d73
    private const val PREFS = "msgmcp_push"
    private const val KEY_ASKED = "msgmcp.push.permission_asked"

    /** What the SDK observes now, mapped to the contract's permission by the core module. */
    fun state(context: Context): AndroidNotificationState {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val granted = if (Build.VERSION.SDK_INT >= 33) {
            enabled && ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
        } else {
            enabled
        }
        return AndroidNotificationState.observe(Build.VERSION.SDK_INT, granted, asked(context))
    }

    /** True on Android 13+ while the permission is not granted and the system may still prompt. */
    fun shouldRequest(activity: Activity): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(activity, PERMISSION) != PackageManager.PERMISSION_GRANTED &&
            (!asked(activity) || ActivityCompat.shouldShowRequestPermissionRationale(activity, PERMISSION))

    /**
     * Shows the system prompt (Android 13+; a no-op below). Forward the activity's
     * onRequestPermissionsResult to [onRequestPermissionsResult] so the device registers the answer.
     */
    fun request(activity: Activity, requestCode: Int = DEFAULT_REQUEST_CODE) {
        if (Build.VERSION.SDK_INT < 33) return
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(PERMISSION), requestCode)
    }

    fun onRequestPermissionsResult(context: Context) {
        MsgmcpPushAndroid.refreshPermission(context)
    }

    private fun asked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED, false)
}
