package com.msgmcp.cdp.android.push

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.msgmcp.cdp.push.PushContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MsgmcpPushTrampolineTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: PushTestFixture

    @Before
    fun setUp() {
        fixture = PushTestFixture(context)
    }

    @After
    fun tearDown() = MsgmcpPushAndroid.attach(null)

    private fun tap(opens: String, target: String?, data: Map<String, String> = emptyMap(), notificationId: Int = 7): Intent {
        val intent = Intent(context, MsgmcpPushTrampolineActivity::class.java)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_NOTIFICATION_ID, notificationId)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_OPENS, opens)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_TARGET, target)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_RECEIPT_TOKEN, PushTestFixture.RECEIPT)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_DATA, MsgmcpPushTrampolineActivity.dataBundle(data))
        val controller = Robolectric.buildActivity(MsgmcpPushTrampolineActivity::class.java, intent).create()
        assertTrue("the trampoline never stays on screen", controller.get().isFinishing)
        return shadowOf(context).nextStartedActivity ?: Intent()
    }

    @Test
    fun webLinkPostsOpenedAndOpensTheBrowser() {
        fixture.attach()

        val started = tap("link", "https://shop.example/sale")

        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://shop.example/sale", started.dataString)
        assertNull("a web page may open in any browser", started.`package`)
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun deepLinkGoesToTheAppCallbackWithTheData() {
        var seen: Pair<String, Map<String, String>>? = null
        fixture.attach { _, link, data ->
            seen = link to data
            true
        }

        val started = tap("deep_link", "shop://item/7", mapOf("coupon" to "A1"))

        assertEquals("shop://item/7" to mapOf("coupon" to "A1"), seen)
        assertNull(started.action)
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun unhandledDeepLinkStaysInsideTheApp() {
        fixture.attach { _, _, _ -> false }

        val started = tap("deep_link", "shop://item/7")

        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("shop://item/7", started.dataString)
        assertEquals(context.packageName, started.`package`)
    }

    @Test
    fun unsubscribeOpensTheConsentScreenWithoutReceipt() {
        fixture.attach()

        val started = tap("consent_screen", null)

        assertEquals(MsgmcpConsentActivity::class.java.name, started.component?.className)
        assertTrue(started.getBooleanExtra(MsgmcpConsentActivity.EXTRA_FROM_UNSUBSCRIBE_ACTION, false))
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun plainTapOpensTheLauncherActivityAndCancelsTheNotification() {
        fixture.attach()
        val launcher = ComponentName(context.packageName, "com.example.MainActivity")
        val packageManager = shadowOf(context.packageManager)
        packageManager.addActivityIfNotPresent(launcher)
        packageManager.addIntentFilterForActivity(
            launcher,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(7, Notification.Builder(context, PushContract.DEFAULT_CHANNEL_ID).build())

        val started = tap("app", null, notificationId = 7)

        assertEquals(launcher, started.component)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun dataBundleRoundTrips() {
        val data = linkedMapOf("a" to "1", "b" to "")
        assertEquals(data, MsgmcpPushTrampolineActivity.dataMap(MsgmcpPushTrampolineActivity.dataBundle(data)))
        assertEquals(emptyMap<String, String>(), MsgmcpPushTrampolineActivity.dataMap(null))
    }
}
