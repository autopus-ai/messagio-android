package com.msgmcp.cdp.android.push

import android.content.Context
import android.content.pm.PackageManager
import com.google.firebase.messaging.FirebaseMessaging

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Fetches the FCM registration token. firebase-messaging 25 deprecates getToken() and
 * onNewToken in favour of register() and onRegistered, but the new path only works once the app
 * opts in with the manifest meta-data [META_INSTALLATION_ID_ENABLED] (register() fails with
 * IllegalStateException otherwise) and on recent Google Play services. So the SDK follows the
 * app's choice: with the opt-in it calls register() and the token arrives through
 * MsgmcpFirebaseMessagingService.onRegistered; without it, it keeps the legacy getToken().
 */
internal object MsgmcpFirebaseToken {
    const val META_INSTALLATION_ID_ENABLED = "firebase_messaging_installation_id_enabled"

    fun fetch(context: Context, onToken: (String) -> Unit) {
        val messaging = FirebaseMessaging.getInstance()
        if (usesRegistrationApi(context)) {
            messaging.register()
        } else {
            // The legacy path is the only one that works without the app's opt-in (see above).
            @Suppress("DEPRECATION")
            messaging.token.addOnSuccessListener { token -> onToken(token) }
        }
    }

    /** True when the app's manifest opts in to installation-id registration (register / onRegistered). */
    fun usesRegistrationApi(context: Context): Boolean = try {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        info.metaData?.getBoolean(META_INSTALLATION_ID_ENABLED, false) == true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
