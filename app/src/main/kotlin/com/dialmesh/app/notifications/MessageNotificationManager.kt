package com.dialmesh.app.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.dialmesh.app.MainActivity
import com.dialmesh.app.R

/**
 * Manages Android notifications for incoming DialMesh encrypted messages,
 * including tap-to-open conversation and inline Direct Reply.
 */
class MessageNotificationManager(
    private val context: Context,
) {
    init {
        ensureChannel()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.nav_messages),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.messages_subtitle)
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun showIncomingMessage(
        conversationIdHex: String,
        senderName: String,
        previewText: String,
        timestampMs: Long,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val notifId = notificationIdFor(conversationIdHex)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_CONVERSATION_ID, conversationIdHex)
        }
        val openPending = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.messages_input_placeholder))
            .build()

        val replyIntent = Intent(context, MessageReplyReceiver::class.java).apply {
            action = ACTION_DIRECT_REPLY
            putExtra(EXTRA_CONVERSATION_ID, conversationIdHex)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPending = PendingIntent.getBroadcast(
            context,
            notifId + 10_000,
            replyIntent,
            replyFlags,
        )

        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            context.getString(R.string.action_send),
            replyPending,
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        val senderPerson = Person.Builder()
            .setName(senderName)
            .setKey(conversationIdHex)
            .build()

        val style = NotificationCompat.MessagingStyle(
            Person.Builder().setName(context.getString(R.string.common_you)).build(),
        ).addMessage(previewText, timestampMs, senderPerson)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_monochrome)
            .setStyle(style)
            .setContentTitle(senderName)
            .setContentText(previewText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(replyAction)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }
    }

    fun cancelForConversation(conversationIdHex: String) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdFor(conversationIdHex))
        }
    }

    private fun notificationIdFor(conversationIdHex: String): Int =
        20_000 + (conversationIdHex.hashCode() and 0x7FFF)

    companion object {
        const val CHANNEL_ID = "dialmesh_messages"
        const val ACTION_DIRECT_REPLY = "com.dialmesh.app.ACTION_DIRECT_REPLY"
        const val KEY_TEXT_REPLY = "key_text_reply"
        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }
}
