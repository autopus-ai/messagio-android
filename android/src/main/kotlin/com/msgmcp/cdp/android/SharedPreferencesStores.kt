package com.msgmcp.cdp.android

import android.annotation.SuppressLint
import android.content.SharedPreferences
import com.msgmcp.cdp.KeyValueStore
import com.msgmcp.cdp.TokenStore

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Anonymous id, consent decisions and the push state, receipt and consent queues in app-private
 * SharedPreferences.
 *
 * commit() rather than apply() on purpose: a consent decision must be on disk before we act on
 * it, and a delivered receipt is written from FirebaseMessagingService.onMessageReceived, after
 * which the system may kill the process at once; apply() only guarantees the write when an
 * Activity or Service lifecycle step drains it, so the receipt could be lost. The values are a few
 * kilobytes and the callers are off the main thread or already on a slow path.
 */
@SuppressLint("ApplySharedPref")
internal class SharedPreferencesKeyValueStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun get(key: String): String? = prefs.getString(key, null)

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).commit()
    }
}

/**
 * Identity token in app-private SharedPreferences (MODE_PRIVATE), deliberately not
 * EncryptedSharedPreferences: androidx.security-crypto is deprecated and its keyset corruption
 * failures are a known source of startup crashes. The token is short-lived (at most 7 days),
 * only lets the holder write events for one user through a write-only endpoint, and lives in
 * the app sandbox. Apps that need more can pass their own [TokenStore], e.g. Keystore-backed.
 */
internal class SharedPreferencesTokenStore(private val prefs: SharedPreferences) : TokenStore {
    override fun load(): String? = prefs.getString(KEY, null)

    // apply() is enough here: a token lost to a crash only means events go out anonymous until
    // the app identifies the user again, which it does on its next login.
    override fun save(token: String) {
        prefs.edit().putString(KEY, token).apply()
    }

    // commit(): on logout the previous user's token must be gone from disk before the next user's
    // events are written, or a crash right after logout would attribute them to the wrong person.
    @SuppressLint("ApplySharedPref")
    override fun clear() {
        prefs.edit().remove(KEY).commit()
    }

    private companion object {
        const val KEY = "msgmcp.identity_token"
    }
}
