package app.phonesync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Keeps the app running with the screen off and the app closed, in one of two modes (see [Share.alwaysOn]).
 *
 * On trigger, the default: nothing runs on a timer and the phone is left to sleep. Android wakes the app for each
 * notification and call log change, and this service adds one more trigger, the screen coming on ([checkIn]).
 *
 * Always On: the old behaviour. A hello every 30 seconds and a clipboard poll every 3, with a wake lock that keeps
 * the CPU awake for those timers (the lock only works through Doze when battery use is Unrestricted for this app).
 *
 * In both, a foreground service stops Android from ending the process. It is started from the app, at boot, and
 * when notification access connects, and Android restarts it if it is ever killed.
 */
class KeepAlive : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val lock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:keepalive").apply {
            setReferenceCounted(false)
        }
    }

    /** Tells the PC the phone is here, and renews the wake lock, which runs out by itself if this stops. */
    private val helloTick = object : Runnable {
        override fun run() {
            lock.acquire(LOCK_MS)
            Sender.send(this@KeepAlive, helloEvent(this@KeepAlive))
            handler.postDelayed(this, HELLO_MS)
        }
    }

    /** While the clipboard is shared, asks the PC for its clipboard text every few seconds. */
    private val clipboardTick = object : Runnable {
        override fun run() {
            if (Share.get(this@KeepAlive, Share.CLIPBOARD)) Clipboard.poll(this@KeepAlive)
            handler.postDelayed(this, CLIPBOARD_MS)
        }
    }

    /** On trigger, the screen coming on refreshes the PC: battery, clipboard, and anything it missed while away. */
    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = checkIn(context)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(this, connected == true)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        // The button on the notification. Everything is already running, only the pause changes.
        if (intent?.action == ACTION_TOGGLE_PAUSE) {
            Share.setPaused(this, !Share.paused(this))
            return START_STICKY
        }
        // A second start must not stack up a second pair of timers. This is also how a change of mode takes effect.
        handler.removeCallbacksAndMessages(null)
        if (Share.alwaysOn(this)) {
            handler.post(helloTick)
            handler.post(clipboardTick)
        } else {
            if (lock.isHeld) lock.release()
            checkIn(this)
        }
        SyncLog.add("running in the background")
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        unregisterReceiver(screenOn)
        handler.removeCallbacksAndMessages(null)
        if (lock.isHeld) lock.release()
        SyncLog.add("stopped running in the background")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "keepalive"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE_PAUSE = "app.phonesync.TOGGLE_PAUSE"
        private const val HELLO_MS = 30_000L
        private const val CLIPBOARD_MS = 3_000L
        private const val LOCK_MS = 120_000L

        @Volatile
        private var instance: KeepAlive? = null

        /** Whether the last thing sent to the PC got through; null until something has been sent. */
        @Volatile
        var connected: Boolean? = null
            private set

        /** Set by the main screen while it is visible, so its status follows. Called from any thread. */
        @Volatile
        var onConnectionChange: (() -> Unit)? = null

        /** Called by the sender after each request, so the notification and the screen say whether the PC is reachable. */
        fun report(ok: Boolean) {
            if (ok == connected) return
            connected = ok
            onConnectionChange?.invoke()
            val service = instance ?: return
            service.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(service, ok))
        }

        /** Shows the notification again, for when sharing was paused or resumed. */
        fun refreshNotification() {
            val service = instance ?: return
            service.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(service, connected == true))
        }

        /** On trigger only: says hello and asks for the PC's clipboard, once. Always On does both on its timers. */
        fun checkIn(context: Context) {
            if (Share.alwaysOn(context) || PcStore.get(context) == null) return
            Sender.send(context, helloEvent(context))
            if (Share.get(context, Share.CLIPBOARD)) Clipboard.poll(context)
        }

        /** Restarts a running service so it picks up the other mode. */
        fun applyMode(context: Context) {
            if (instance == null) start(context) else context.startForegroundService(Intent(context, KeepAlive::class.java))
        }

        /** Does nothing without a paired PC, or when it is already running. Android can refuse (the app is in the background and not allowed to start it). */
        fun start(context: Context) {
            if (instance != null || PcStore.get(context) == null) return
            try {
                context.startForegroundService(Intent(context, KeepAlive::class.java))
            } catch (e: IllegalStateException) {
                SyncLog.add("can't run in the background yet: ${e.message}")
            }
        }

        private fun notification(context: Context, ok: Boolean): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.keepalive_channel), NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val paused = Share.paused(context)
            val toggle = PendingIntent.getService(
                context, 1, Intent(context, KeepAlive::class.java).setAction(ACTION_TOGGLE_PAUSE), PendingIntent.FLAG_IMMUTABLE,
            )
            val text = when {
                paused -> R.string.keepalive_paused
                ok -> R.string.keepalive_connected
                Share.alwaysOn(context) -> R.string.keepalive_waiting
                else -> R.string.keepalive_unreachable
            }
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getString(text))
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(if (paused) R.string.resume_action else R.string.pause_action), toggle).build())
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .build()
        }
    }
}
