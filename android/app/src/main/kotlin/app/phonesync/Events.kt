package app.phonesync

import android.app.Notification
import android.content.Context
import android.os.Build
import android.provider.CallLog
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/** Says which phone this is and what it shares, so the PC can hide the menus for what is off. */
fun helloEvent(context: Context): JSONObject = JSONObject()
    .put("type", "hello")
    .put("phone", Build.MODEL)
    .put("share", JSONObject()
        .put("notifications", Share.get(context, Share.NOTIFICATIONS))
        .put("calls", Share.get(context, Share.CALLS)))

fun notificationJson(context: Context, sbn: StatusBarNotification): JSONObject {
    val extras = sbn.notification.extras
    val app = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
    } catch (e: Exception) {
        sbn.packageName
    }
    val text = extras.getCharSequence("android.bigText") ?: extras.getCharSequence("android.text")
    return JSONObject()
        .put("key", sbn.key)
        .put("package", sbn.packageName)
        .put("app", app)
        .put("title", extras.getCharSequence("android.title")?.toString() ?: "")
        .put("text", text?.toString() ?: "")
        .put("time", sbn.postTime)
}

/**
 * Why a notification is not worth sending to the PC, or null when it should be sent.
 * Group summaries are the "3 new messages" line Android adds on top of the messages it already
 * reported. Ongoing ones are things like a playing track or a running service.
 */
fun skipReason(context: Context, sbn: StatusBarNotification): String? {
    val flags = sbn.notification.flags
    return when {
        sbn.packageName == context.packageName -> "our own notification"
        flags and Notification.FLAG_GROUP_SUMMARY != 0 -> "group summary"
        flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0 -> "ongoing"
        else -> null
    }
}

fun notificationPosted(context: Context, sbn: StatusBarNotification): JSONObject =
    notificationJson(context, sbn).put("type", "notification_posted")

fun notificationRemoved(sbn: StatusBarNotification): JSONObject =
    JSONObject().put("type", "notification_removed").put("key", sbn.key)

fun notificationsSnapshot(context: Context, active: Array<StatusBarNotification>): JSONObject {
    val list = JSONArray()
    for (sbn in active) {
        if (skipReason(context, sbn) == null) list.put(notificationJson(context, sbn))
    }
    return JSONObject().put("type", "notifications_snapshot").put("notifications", list)
}

/** The last 50 calls, or null when the call log permission has not been granted. */
fun callsSnapshot(context: Context): JSONObject? {
    val list = JSONArray()
    try {
        val projection = arrayOf(
            CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION,
        )
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, projection, null, null, "date DESC")?.use { c ->
            while (c.moveToNext() && list.length() < 50) {
                val kind = when (c.getInt(3)) {
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE -> "missed"
                    CallLog.Calls.REJECTED_TYPE -> "rejected"
                    else -> "incoming"
                }
                list.put(
                    JSONObject()
                        .put("id", c.getLong(0).toString())
                        .put("kind", kind)
                        .put("number", c.getString(1) ?: "")
                        .put("name", c.getString(2) ?: "")
                        .put("start", c.getLong(4))
                        .put("duration", c.getLong(5)),
                )
            }
        }
    } catch (e: SecurityException) {
        return null
    }
    return JSONObject().put("type", "calls_snapshot").put("calls", list)
}
