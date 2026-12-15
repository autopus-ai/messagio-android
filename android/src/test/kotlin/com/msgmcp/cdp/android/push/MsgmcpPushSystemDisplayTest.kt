package com.msgmcp.cdp.android.push

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.msgmcp.cdp.push.PushContract
import com.msgmcp.cdp.push.PushTapKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** An app in `system` display mode, whose non-ad pushes the system draws when backgrounded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MsgmcpPushSystemDisplayTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private lateinit var fixture: PushTestFixture

    @Before
    fun setUp() {
        fixture = PushTestFixture(context)
    }

    @After
    fun tearDown() = MsgmcpPushAndroid.attach(null)

    /** The intent FCM builds for click_action: the action, the app package, every data key as a string extra. */
    private fun clickIntent(vararg extra: Pair<String, String>): Intent {
        val intent = Intent(MsgmcpPushLaunch.ACTION_OPEN).setPackage(context.packageName)
        PushTestFixture.payload(DISPLAY to "system", *extra).forEach { (key, value) -> intent.putExtra(key, value) }
        return intent.putExtra("google.message_id", "0:1760000000000000%abc").putExtra("google.sent_time", 1L)
    }

    private fun open(intent: Intent): Intent {
        // The resolved component, as the system would start it from FCM's PendingIntent.
        intent.component = ComponentName(context, MsgmcpPushTrampolineActivity::class.java)
        val controller = Robolectric.buildActivity(MsgmcpPushTrampolineActivity::class.java, intent).create()
        assertTrue("the trampoline never stays on screen", controller.get().isFinishing)
        return shadowOf(context).nextStartedActivity ?: Intent()
    }

    private fun addLauncher(): ComponentName {
        val launcher = ComponentName(context.packageName, "com.example.MainActivity")
        val packageManager = shadowOf(context.packageManager)
        packageManager.addActivityIfNotPresent(launcher)
        packageManager.addIntentFilterForActivity(
            launcher,
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) },
        )
        return launcher
    }

    @Test
    fun clickActionResolvesToTheTrampoline() {
        val intent = Intent(MsgmcpPushLaunch.ACTION_OPEN).setPackage(context.packageName)

        val resolved = context.packageManager.resolveActivity(intent, 0)

        assertEquals(MsgmcpPushTrampolineActivity::class.java.name, resolved?.activityInfo?.name)
    }

    @Test
    fun systemTapOnWebLinkPostsOpenedAndOpensTheBrowser() {
        fixture.attach()

        val started = open(clickIntent(PushContract.KEY_URL to "https://shop.example/sale"))

        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://shop.example/sale", started.dataString)
        assertNull(started.`package`)
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun systemTapOnDeepLinkRebuildsTheCustomData() {
        var seen: Pair<String, Map<String, String>>? = null
        fixture.attach { _, link, data ->
            seen = link to data
            true
        }

        open(clickIntent(PushContract.KEY_DEEP_LINK to "shop://item/7", PushContract.KEY_DATA to """{"coupon":"A1"}"""))

        assertEquals("shop://item/7" to mapOf("coupon" to "A1"), seen)
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun systemTapWithoutTargetOpensTheApp() {
        fixture.attach()
        val launcher = addLauncher()

        val started = open(clickIntent())

        assertEquals(launcher, started.component)
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun openActionWithoutPushDataOpensTheAppWithoutReceipt() {
        fixture.attach()
        val launcher = addLauncher()

        val started = open(Intent(MsgmcpPushLaunch.ACTION_OPEN).putExtra("order_id", "42"))

        assertEquals(launcher, started.component)
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun handleLaunchIntentPostsOpenedOncePerIntent() {
        fixture.attach()
        val intent = clickIntent(PushContract.KEY_URL to "https://shop.example/sale")

        val spec = MsgmcpPushAndroid.handleLaunchIntent(intent)

        assertNotNull(spec)
        assertEquals(PushTapKind.LINK, spec!!.tap.kind)
        assertEquals("https://shop.example/sale", spec.tap.target)
        assertNull("a recreated activity reads the same intent again", MsgmcpPushAndroid.handleLaunchIntent(intent))
        assertEquals(listOf(PushTestFixture.RECEIPT to "opened"), fixture.receipts())
    }

    @Test
    fun handleLaunchIntentIgnoresForeignHistoryAndNull() {
        fixture.attach()
        val replayed = clickIntent().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

        assertNull(MsgmcpPushAndroid.handleLaunchIntent(null))
        assertNull(MsgmcpPushAndroid.handleLaunchIntent(Intent(Intent.ACTION_MAIN).putExtra("order_id", "42")))
        assertNull(MsgmcpPushAndroid.handleLaunchIntent(replayed))
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun extrasKeepOnlyMsgmcpStrings() {
        val data = MsgmcpPushLaunch.dataFromExtras(clickIntent().putExtra("msgmcp_number", 3).extras)

        assertEquals("system", data[DISPLAY])
        assertEquals(PushTestFixture.RECEIPT, data[PushContract.KEY_RECEIPT_TOKEN])
        assertTrue(data.keys.all { it.startsWith("msgmcp_") })
        assertNull(data["msgmcp_number"])
        assertEquals(emptyMap<String, String>(), MsgmcpPushLaunch.dataFromExtras(null))
    }

    @Test
    fun foregroundSystemPushIsDrawnBySdkWithDeliveredReceipt() {
        fixture.attach()

        // In the foreground FCM hands the notification message to onMessageReceived with its data.
        val handled = MsgmcpPushDelegate.onMessageReceived(context, PushTestFixture.payload(DISPLAY to "system"))

        assertTrue(handled)
        assertEquals(PushContract.DEFAULT_CHANNEL_ID, shadowOf(manager).allNotifications.single().channelId)
        assertEquals(listOf(PushTestFixture.RECEIPT to "delivered"), fixture.receipts())
    }

    @Test
    fun defaultChannelIsCreatedOnceWithItsName() {
        manager.deleteNotificationChannel(PushContract.DEFAULT_CHANNEL_ID)

        MsgmcpPushAndroid.ensureDefaultChannel(context, "알림")
        MsgmcpPushAndroid.ensureDefaultChannel(context, "다른 이름")

        val channel = manager.getNotificationChannel(PushContract.DEFAULT_CHANNEL_ID)
        assertEquals("알림", channel.name)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
    }

    private companion object {
        const val DISPLAY = "msgmcp_display"
    }
}
