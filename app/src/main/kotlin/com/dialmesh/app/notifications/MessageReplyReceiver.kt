package com.dialmesh.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.dialmesh.app.DialMeshApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles inline Direct Reply from Android message notifications.
 */
class MessageReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MessageNotificationManager.ACTION_DIRECT_REPLY) return
        val conversationId = intent.getStringExtra(MessageNotificationManager.EXTRA_CONVERSATION_ID) ?: return
        val notifId = intent.getIntExtra(MessageNotificationManager.EXTRA_NOTIFICATION_ID, -1)
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(MessageNotificationManager.KEY_TEXT_REPLY)
            ?.toString()
            ?.trim()
            .orEmpty()

        if (replyText.isBlank()) return

        val app = context.applicationContext as? DialMeshApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                app.container.messagingEngine.sendTextMessage(
                    recipientNodeIdHex = conversationId,
                    text = replyText,
                )
                if (notifId >= 0) {
                    NotificationManagerCompat.from(context).cancel(notifId)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
