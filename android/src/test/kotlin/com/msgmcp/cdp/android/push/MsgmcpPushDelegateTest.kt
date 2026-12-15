package com.msgmcp.cdp.android.push

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.messaging.RemoteMessage
import com.msgmcp.cdp.push.PushContract
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MsgmcpPushDelegateTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private lateinit var fixture: PushTestFixture

    @Before
    fun setUp() {
        fixture = PushTestFixture(context)
        fixture.attach()
    }

    @After
    fun tearDown() = MsgmcpPushAndroid.attach(null)

    @Test
    fun foreignMessageIsLeftToTheApp() {
        val handled = MsgmcpPushDelegate.onMessageReceived(context, mapOf("order_id" to "42"))

        assertFalse(handled)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun remoteMessageIsDrawnAndDeliveredReceiptQueued() {
        val message = RemoteMessage.Builder("sender@fcm.googleapis.com").setData(PushTestFixture.payload()).build()

        assertTrue(MsgmcpPushDelegate.onMessageReceived(context, message))

        val notification = shadowOf(manager).allNotifications.single()
        assertEquals("주문이 출발했어요", NotificationCompat.getContentTitle(notification))
        assertEquals("오늘 도착 예정입니다", NotificationCompat.getContentText(notification))
        assertEquals(PushContract.DEFAULT_CHANNEL_ID, notification.channelId)
        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals(listOf(PushTestFixture.RECEIPT to "delivered"), fixture.receipts())
    }

    @Test
    fun namedChannelIsUsedOnlyWhenTheAppCreatedIt() {
        // The notification id is the receipt token's hash, so each push is looked up by its token.
        MsgmcpPushDelegate.onMessageReceived(context, PushTestFixture.payload(PushContract.KEY_CHANNEL_ID to "orders"))
        val first = shadowOf(manager).getNotification(PushTestFixture.RECEIPT.hashCode())
        assertEquals(PushContract.DEFAULT_CHANNEL_ID, first.channelId)

        manager.createNotificationChannel(NotificationChannel("orders", "주문", NotificationManager.IMPORTANCE_HIGH))
        val second = PushTestFixture.payload(PushContract.KEY_CHANNEL_ID to "orders", PushContract.KEY_RECEIPT_TOKEN to "rt-2")
        MsgmcpPushDelegate.onMessageReceived(context, second)
        assertEquals("orders", shadowOf(manager).getNotification("rt-2".hashCode()).channelId)
    }

    @Test
    fun advertisementGetsCustomerButtonsThenUnsubscribe() {
        val buttons = """[{"id":"msgmcp_b1","label":"보기","url":"https://shop.example/a"},""" +
            """{"id":"msgmcp_b2","label":"앱에서","url":"shop://item/7"},""" +
            """{"id":"msgmcp_b3","label":"넘침","url":"https://shop.example/c"}]"""
        val data = PushTestFixture.payload(
            PushContract.KEY_AD to "1",
            PushContract.KEY_BUTTONS to buttons,
            PushContract.KEY_THREAD to "sale",
        )

        MsgmcpPushDelegate.onMessageReceived(context, data)

        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(listOf("보기", "앱에서", PushContract.UNSUBSCRIBE_LABEL), notification.actions.map { it.title.toString() })
        assertEquals("sale", notification.group)
    }

    @Test
    fun nothingIsDeliveredWhileNotificationsAreOff() {
        shadowOf(manager).setNotificationsEnabled(false)

        assertTrue(MsgmcpPushDelegate.onMessageReceived(context, PushTestFixture.payload()))

        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun payloadWithoutReceiptTokenIsShownWithoutReceipt() {
        val data = PushTestFixture.payload().toMutableMap().apply { remove(PushContract.KEY_RECEIPT_TOKEN) }

        MsgmcpPushDelegate.onMessageReceived(context, data)

        assertEquals(1, shadowOf(manager).allNotifications.size)
        assertTrue(fixture.receipts().isEmpty())
    }

    @Test
    fun tapOpensTheTrampolineWithTheTapAndData() {
        val data = PushTestFixture.payload(
            PushContract.KEY_URL to "https://shop.example/sale",
            PushContract.KEY_DATA to """{"coupon":"A1","n":3}""",
        )

        MsgmcpPushDelegate.onMessageReceived(context, data)

        val notification = shadowOf(manager).allNotifications.single()
        val intent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(MsgmcpPushTrampolineActivity::class.java.name, intent.component?.className)
        assertEquals("link", intent.getStringExtra(MsgmcpPushTrampolineActivity.EXTRA_OPENS))
        assertEquals("https://shop.example/sale", intent.getStringExtra(MsgmcpPushTrampolineActivity.EXTRA_TARGET))
        assertEquals(PushTestFixture.RECEIPT, intent.getStringExtra(MsgmcpPushTrampolineActivity.EXTRA_RECEIPT_TOKEN))
        assertNull(intent.getStringExtra(MsgmcpPushTrampolineActivity.EXTRA_ACTION_ID))
        // Only string values of msgmcp_data reach the app.
        val extras = MsgmcpPushTrampolineActivity.dataMap(intent.getBundleExtra(MsgmcpPushTrampolineActivity.EXTRA_DATA))
        assertEquals(mapOf("coupon" to "A1"), extras)
    }

    @Test
    fun swipeQueuesTheDismissedReceipt() {
        MsgmcpPushDelegate.onMessageReceived(context, PushTestFixture.payload())
        val deleteIntent = shadowOf(shadowOf(manager).allNotifications.single().deleteIntent).savedIntent

        MsgmcpPushDismissReceiver().onReceive(context as Context, deleteIntent)

        assertEquals(
            listOf(PushTestFixture.RECEIPT to "delivered", PushTestFixture.RECEIPT to "dismissed"),
            fixture.receipts(),
        )
    }
}
