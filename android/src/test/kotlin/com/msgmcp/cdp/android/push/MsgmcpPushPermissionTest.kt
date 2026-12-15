package com.msgmcp.cdp.android.push

import android.app.Application
import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.msgmcp.cdp.push.AndroidNotificationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class MsgmcpPushPermissionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    @Config(sdk = [35])
    fun android13AndLaterNeedThePostNotificationsGrant() {
        assertEquals(AndroidNotificationState.NOT_ASKED, MsgmcpPushPermission.state(context))

        shadowOf(context).grantPermissions(MsgmcpPushPermission.PERMISSION)
        assertEquals(AndroidNotificationState.GRANTED, MsgmcpPushPermission.state(context))

        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        assertEquals(AndroidNotificationState.NOT_ASKED, MsgmcpPushPermission.state(context))
    }

    @Test
    @Config(sdk = [30])
    fun beforeAndroid13OnlyTheAppSwitchCounts() {
        assertEquals(AndroidNotificationState.PRE33_ENABLED, MsgmcpPushPermission.state(context))

        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        assertEquals(AndroidNotificationState.PRE33_DISABLED, MsgmcpPushPermission.state(context))
    }

    @Test
    @Config(sdk = [35])
    fun tokenPathFollowsTheAppsRegistrationOptIn() {
        assertFalse(MsgmcpFirebaseToken.usesRegistrationApi(context))

        val info: ApplicationInfo = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).applicationInfo!!
        info.metaData = Bundle().apply { putBoolean(MsgmcpFirebaseToken.META_INSTALLATION_ID_ENABLED, true) }
        assertTrue(MsgmcpFirebaseToken.usesRegistrationApi(context))
    }
}
