package com.msgmcp.cdp.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.msgmcp.cdp.DeviceContext
import com.msgmcp.cdp.FileQueueStore
import com.msgmcp.cdp.MsgmcpCallbacks
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.MsgmcpConfig
import com.msgmcp.cdp.TokenStore
import java.io.File

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Builds a [MsgmcpCdp] wired to Android storage: the queue in filesDir, settings and the token
 * in app-private SharedPreferences, and a flush whenever the app goes to the background so
 * queued events are not stranded until the next launch.
 */
object MsgmcpCdpAndroid {
    private const val PREFS = "msgmcp_cdp"

    /** Call once, from Application.onCreate, and keep the returned client. */
    fun create(
        context: Context,
        publishableKey: String,
        baseUrl: String,
        callbacks: MsgmcpCallbacks = object : MsgmcpCallbacks {},
        tokenStore: TokenStore? = null,
        productAnalytics: Boolean = false,
    ): MsgmcpCdp {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val config = MsgmcpConfig(
            publishableKey = publishableKey,
            baseUrl = baseUrl,
            device = DeviceContext(
                appId = app.packageName,
                appVersion = appVersion(app),
                osVersion = Build.VERSION.RELEASE,
            ),
            queueStore = FileQueueStore(File(app.filesDir, "msgmcp/queue.jsonl")),
            keyValueStore = SharedPreferencesKeyValueStore(prefs),
            tokenStore = tokenStore ?: SharedPreferencesTokenStore(prefs),
            callbacks = callbacks,
            productAnalytics = productAnalytics,
        )
        val client = MsgmcpCdp(config)
        // addObserver must run on the main thread; Application.onCreate already does.
        ProcessLifecycleOwner.get().lifecycle.addObserver(ProductLifecycle(client))
        return client
    }

    private fun appVersion(context: Context): String? = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
}

internal class ProductLifecycle(private val client: MsgmcpCdp) : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) = client.appOpened()

    override fun onStop(owner: LifecycleOwner) {
        client.appBackgrounded()
        client.flush()
    }
}
