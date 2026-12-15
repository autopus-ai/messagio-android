package com.msgmcp.cdp.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SharedPreferencesStoresTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun prefs() = context.getSharedPreferences("msgmcp_store_test", Context.MODE_PRIVATE)

    @Test
    fun keyValueStoreWritesThroughToThePreferences() {
        val store = SharedPreferencesKeyValueStore(prefs())

        store.put("msgmcp.consent", "granted")
        assertEquals("granted", store.get("msgmcp.consent"))
        // A new reader of the same file sees the value: it was written, not only cached.
        assertEquals("granted", SharedPreferencesKeyValueStore(prefs()).get("msgmcp.consent"))

        store.remove("msgmcp.consent")
        assertNull(store.get("msgmcp.consent"))
    }

    @Test
    fun tokenStoreSavesAndClears() {
        val store = SharedPreferencesTokenStore(prefs())

        store.save("header.payload.signature")
        assertEquals("header.payload.signature", store.load())

        store.clear()
        assertNull(store.load())
        assertNull(prefs().getString("msgmcp.identity_token", null))
    }
}
