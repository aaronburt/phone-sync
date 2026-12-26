package app.phonesync

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification

class ReplyTarget(val intent: PendingIntent, val input: RemoteInput)

fun replyTarget(notification: Notification): ReplyTarget? {
    val actions = notification.actions?.toList().orEmpty() + Notification.WearableExtender(notification).actions
    for (action in actions) {
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: continue
        return ReplyTarget(action.actionIntent ?: continue, input)
    }
    return null
}

private fun shown(context: Context, key: String): StatusBarNotification? {
    val active = try {
        SyncService.instance?.activeNotifications
    } catch (e: SecurityException) {
        null
    }
    return active?.firstOrNull { it.key == key && skipReason(context, it) == null }
}

fun dismiss(context: Context, key: String, time: Long): String? {
    if (!Share.get(context, Share.NOTIFICATIONS)) return "notification sharing is off on the phone"
    val sbn = shown(context, key) ?: return "that notification is gone"
    if (sbn.postTime > time) return "it has changed since"
    SyncService.instance?.cancelNotification(key)
    return null
}

fun reply(context: Context, key: String, text: String): String? {
    if (!Share.get(context, Share.NOTIFICATIONS)) return "notification sharing is off on the phone"
    val sbn = shown(context, key) ?: return "that notification is gone"
    val target = replyTarget(sbn.notification) ?: return "the app no longer offers a reply"
    val filled = Intent()
    val results = Bundle().apply { putCharSequence(target.input.resultKey, text) }
    RemoteInput.addResultsToIntent(arrayOf(target.input), filled, results)
    return try {
        target.intent.send(context, 0, filled)
        null
    } catch (e: PendingIntent.CanceledException) {
        "the app refused it"
    }
}
