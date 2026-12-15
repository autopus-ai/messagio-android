package com.msgmcp.cdp.android.push

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.msgmcp.cdp.push.PushContract
import com.msgmcp.cdp.push.PushNotificationSpec
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// UNVERIFIED: this file compiles (-PwithAndroid=true) but has not run on a device.

/**
 * Builds the notification from a [PushNotificationSpec]: channel (falling back to msgmcp_default
 * when the app never created the named one), big text, the https image, the group, and up to two
 * customer buttons plus 수신거부 on an ad. Every tap goes through [MsgmcpPushTrampolineActivity] so
 * the opened receipt is posted before the link opens; a swipe goes to [MsgmcpPushDismissReceiver].
 */
internal object MsgmcpNotificationBuilder {
    private const val IMAGE_MAX_BYTES = 1_048_576
    private const val IMAGE_TIMEOUT_MS = 5_000

    /** Returns true when the notification was posted. */
    fun show(context: Context, spec: PushNotificationSpec): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        val notificationId = (spec.receiptToken ?: "${spec.title}\n${spec.body}\n${System.nanoTime()}").hashCode()
        val builder = NotificationCompat.Builder(context, channelFor(context, spec.channelId))
            .setSmallIcon(MsgmcpPushAndroid.smallIcon)
            .setContentTitle(spec.title)
            .setContentText(spec.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(spec.body))
            .setAutoCancel(true)
            .setContentIntent(tapIntent(context, notificationId, 0, spec, spec.tap.kind.wire, spec.tap.target))
            .setDeleteIntent(dismissIntent(context, notificationId, spec.receiptToken))
        spec.thread?.let { builder.setGroup(it) }
        spec.image?.let { url -> download(url) }?.let { bitmap ->
            builder.setLargeIcon(bitmap)
            builder.setStyle(NotificationCompat.BigPictureStyle().bigPicture(bitmap).setSummaryText(spec.body))
        }
        spec.actions.forEachIndexed { index, action ->
            val intent = tapIntent(context, notificationId, index + 1, spec, action.opens.wire, action.target, action.id)
            builder.addAction(0, action.label, intent)
        }
        return try {
            manager.notify(notificationId, builder.build())
            true
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS was revoked between the check and the post.
            false
        }
    }

    private fun channelFor(context: Context, channelId: String): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        return if (manager?.getNotificationChannel(channelId) != null) channelId else PushContract.DEFAULT_CHANNEL_ID
    }

    private fun tapIntent(
        context: Context,
        notificationId: Int,
        slot: Int,
        spec: PushNotificationSpec,
        opens: String,
        target: String?,
        actionId: String? = null,
    ): PendingIntent {
        val intent = Intent(context, MsgmcpPushTrampolineActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_NOTIFICATION_ID, notificationId)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_OPENS, opens)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_TARGET, target)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_ACTION_ID, actionId)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_RECEIPT_TOKEN, spec.receiptToken)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_DATA, MsgmcpPushTrampolineActivity.dataBundle(spec.data))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(context, requestCode(notificationId, slot), intent, flags)
    }

    private fun dismissIntent(context: Context, notificationId: Int, receiptToken: String?): PendingIntent {
        val intent = Intent(context, MsgmcpPushDismissReceiver::class.java)
            .putExtra(MsgmcpPushTrampolineActivity.EXTRA_RECEIPT_TOKEN, receiptToken)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, requestCode(notificationId, 7), intent, flags)
    }

    // Distinct per notification and slot, so one notification's intents never replace another's.
    private fun requestCode(notificationId: Int, slot: Int): Int = notificationId * 8 + slot

    private fun download(url: String): Bitmap? {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: IOException) {
            return null
        }
        return try {
            connection.connectTimeout = IMAGE_TIMEOUT_MS
            connection.readTimeout = IMAGE_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            if (connection.responseCode !in 200..299) return null
            val bytes = connection.inputStream.use { stream ->
                val buffer = stream.readNBytesCompat(IMAGE_MAX_BYTES + 1)
                if (buffer.size > IMAGE_MAX_BYTES) return null
                buffer
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    // InputStream.readNBytes needs API 33; this reads up to [limit] bytes on any level.
    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16_384)
        while (out.size() < limit) {
            val read = read(chunk, 0, minOf(chunk.size, limit - out.size()))
            if (read < 0) break
            out.write(chunk, 0, read)
        }
        return out.toByteArray()
    }
}
