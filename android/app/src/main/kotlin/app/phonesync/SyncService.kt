package app.phonesync

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Android starts and keeps this running once the user turns on notification access.
 * It forwards notifications and call log changes to the PC.
 */
class SyncService : NotificationListenerService() {
    private val handler = Handler(Looper.getMainLooper())

    private val helloTick = object : Runnable {
        override fun run() {
            Sender.send(this@SyncService, helloEvent())
            handler.postDelayed(this, 30_000)
        }
    }

    private val callsChanged = Runnable { sendCalls() }

    private val callObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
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
        handler.post(helloTick)
        resync()
    }

    override fun onListenerDisconnected() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        contentResolver.unregisterContentObserver(callObserver)
        SyncLog.add("stopped listening")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val reason = skipReason(this, sbn)
        if (reason != null) {
            SyncLog.add("skipped ${sbn.packageName}: $reason")
            return
        }
        Sender.send(this, notificationPosted(this, sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // Skipped notifications were never sent, so there is nothing to remove on the PC.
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
        Sender.send(this, helloEvent(), notificationsSnapshot(this, active))
        sendCalls()
    }

    private fun sendCalls() {
        val calls = callsSnapshot(this)
        if (calls == null) SyncLog.add("call log permission missing, calls not sent") else Sender.send(this, calls)
    }

    companion object {
        @Volatile
        var instance: SyncService? = null
    }
}
