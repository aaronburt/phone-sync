package app.phonesync

import android.content.ComponentName
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android starts and keeps this running once the user turns on notification access.
 * It forwards notifications and call log changes to the PC. [KeepAlive] says hello.
 */
class SyncService : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())

    private val callsChanged = Runnable { sendCalls() }

    private val callObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            // Keeps the phone awake through the short wait below. The lock runs out by itself.
            getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:calls").acquire(5000)
            handler.removeCallbacks(callsChanged)
            handler.postDelayed(callsChanged, 1000)
        }
    }

    override fun onListenerConnected() {
        instance = this
        try {
            contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callObserver)
        } catch (e: SecurityException) {
            SyncLog.add("call log permission missing, not watching calls")
        }
        SyncLog.add("listening for notifications")
        // Android starts this service by itself, also after a restart, so this is a way to bring the background service back too.
        KeepAlive.start(this)
        resync()
    }

    override fun onListenerDisconnected() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        contentResolver.unregisterContentObserver(callObserver)
        SyncLog.add("stopped listening")
        // Android drops listeners now and then (for memory, or when the app is swiped away); this asks to be connected again.
        requestRebind(ComponentName(this, SyncService::class.java))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!Share.get(this, Share.NOTIFICATIONS)) return
        val reason = skipReason(this, sbn)
        if (reason != null) {
            SyncLog.add("skipped ${sbn.packageName}: $reason")
            return
        }
        sendIcons(listOf(sbn.packageName))
        Sender.send(this, notificationPosted(this, sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // Skipped notifications were never sent, so there is nothing to remove on the PC.
        if (!Share.get(this, Share.NOTIFICATIONS)) return
        if (skipReason(this, sbn) != null) return
        Sender.send(this, notificationRemoved(sbn))
    }

    /** Sends everything that is current: hello, the notifications showing now, and the call log. */
    fun resync() {
        val active = try {
            activeNotifications ?: emptyArray()
        } catch (e: SecurityException) {
            emptyArray()
        }
        // A snapshot with nothing in it clears what the PC still shows from before a switch was turned off.
        val shown = if (Share.get(this, Share.NOTIFICATIONS)) active else emptyArray()
        val snapshot = notificationsSnapshot(this, shown)
        val packages = shown.filter { skipReason(this, it) == null }.map { it.packageName }.toSet()
        Sender.send(this, helloEvent(this), snapshot)
        sendIcons(packages)
        sendCalls()
        if (Share.get(this, Share.CLIPBOARD)) Clipboard.poll(this)
    }

    /** One request per icon, because together they would be bigger than the PC accepts in one. */
    private fun sendIcons(packages: Collection<String>) {
        for (event in Icons.eventsFor(this, packages)) Sender.send(this, event)
    }

    private fun sendCalls() {
        if (!Share.get(this, Share.CALLS)) {
            Sender.send(this, JSONObject().put("type", "calls_snapshot").put("calls", JSONArray()))
            return
        }
        val photos = HashMap<String, Uri>()
        val calls = callsSnapshot(this, photos)
        if (calls == null) {
            SyncLog.add("call log permission missing, calls not sent")
            return
        }
        Sender.send(this, calls)
        // One request per photo, like the icons.
        for (event in Contacts.photoEvents(this, photos)) Sender.send(this, event)
    }

    companion object {
        @Volatile
        var instance: SyncService? = null
    }
}
