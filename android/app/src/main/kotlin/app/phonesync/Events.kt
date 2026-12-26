package app.phonesync

import android.app.Notification
import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.provider.CallLog
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

fun helloEvent(context: Context): JSONObject {
    val hello = JSONObject()
        .put("type", "hello")
        .put("phone", Build.MODEL)
        .put("control", true)
        .put("share", JSONObject()
            .put("notifications", Share.get(context, Share.NOTIFICATIONS))
            .put("calls", Share.get(context, Share.CALLS))
            .put("clipboard", Share.get(context, Share.CLIPBOARD)))
    if (KeepAlive.level(context) != Level.HELD) hello.put("mode", "on_trigger")
    if (Share.paused(context)) return hello.put("paused", true)
    hello.put("network", networkKind(context))
    val battery = context.getSystemService(BatteryManager::class.java)
    val percent = battery?.let { batteryPercent(it.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)) }
    if (battery != null && percent != null) hello.put("battery", percent).put("charging", battery.isCharging)
    return hello
}

fun batteryPercent(raw: Int): Int? = if (raw in 1..100) raw else null

fun networkKind(context: Context): String {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return "none"
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return "none") ?: return "none"
    return when {
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> "other"
    }
}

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
        .put("reply", replyTarget(sbn.notification) != null)
        .put("progress", inProgress(sbn.notification))
}

fun inProgress(notification: Notification): Boolean {
    val extras = notification.extras
    return inProgress(
        extras.getInt(Notification.EXTRA_PROGRESS),
        extras.getInt(Notification.EXTRA_PROGRESS_MAX),
        extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE),
    )
}

fun inProgress(progress: Int, max: Int, indeterminate: Boolean): Boolean =
    indeterminate || (max > 0 && progress < max)

fun skipReason(context: Context, sbn: StatusBarNotification): String? {
    val flags = sbn.notification.flags
    return when {
        sbn.packageName == context.packageName -> "our own notification"
        !Apps.allowed(context, sbn.packageName) -> "app turned off"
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

fun callsSnapshot(context: Context, photos: MutableMap<String, Uri> = mutableMapOf()): JSONObject? {
    val list = JSONArray()
    val contacts = HashMap<String, Contacts.Match?>()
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
                val number = c.getString(1) ?: ""
                val contact = contacts.getOrPut(number) { Contacts.lookup(context, number) }
                contact?.photo?.let { photos[number] = it }
                list.put(
                    JSONObject()
                        .put("id", c.getLong(0).toString())
                        .put("kind", kind)
                        .put("number", number)
                        .put("name", contact?.name?.ifEmpty { null } ?: c.getString(2) ?: "")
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
