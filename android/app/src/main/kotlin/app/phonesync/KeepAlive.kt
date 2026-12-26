package app.phonesync

import android.annotation.SuppressLint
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

class KeepAlive : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val lock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:keepalive").apply {
            setReferenceCounted(false)
        }
    }

    private val helloTick = object : Runnable {
        override fun run() {
            lock.acquire(LOCK_MS)
            Sender.send(this@KeepAlive, helloEvent(this@KeepAlive))
            handler.postDelayed(this, HELLO_MS)
        }
    }

    private val clipboardTick = object : Runnable {
        override fun run() {
            if (Share.get(this@KeepAlive, Share.CLIPBOARD)) Clipboard.poll(this@KeepAlive)
            handler.postDelayed(this, CLIPBOARD_MS)
        }
    }

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) Ringer.stop(context) else checkIn(context)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerReceiver(screenOn, IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) })
    }

    @SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(this, connected == true)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (intent?.action == ACTION_TOGGLE_PAUSE) {
            Share.setPaused(this, !Share.paused(this))
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP_RING) {
            Ringer.stop(this)
            return START_STICKY
        }
        handler.removeCallbacksAndMessages(null)
        if (Share.alwaysOn(this)) {
            handler.post(helloTick)
            handler.post(clipboardTick)
        } else {
            if (lock.isHeld) lock.release()
            checkIn(this)
        }
        Commands.ensure(this)
        SyncLog.add("running in the background")
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        Commands.stop()
        Ringer.stop(this)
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
        private const val ACTION_STOP_RING = "app.phonesync.STOP_RING"
        private const val HELLO_MS = 30_000L
        private const val CLIPBOARD_MS = 3_000L
        private const val LOCK_MS = 120_000L

        @Volatile
        private var instance: KeepAlive? = null

        @Volatile
        var connected: Boolean? = null
            private set

        @Volatile
        var onConnectionChange: (() -> Unit)? = null

        val running: Boolean get() = instance != null

        fun stopRingIntent(context: Context): PendingIntent = PendingIntent.getService(
            context, 2, Intent(context, KeepAlive::class.java).setAction(ACTION_STOP_RING), PendingIntent.FLAG_IMMUTABLE,
        )

        fun report(ok: Boolean) {
            if (ok == connected) return
            connected = ok
            onConnectionChange?.invoke()
            val service = instance ?: return
            service.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(service, ok))
        }

        fun refreshNotification() {
            val service = instance ?: return
            service.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(service, connected == true))
        }

        fun checkIn(context: Context) {
            if (Share.alwaysOn(context) || PcStore.get(context) == null) return
            Sender.send(context, helloEvent(context))
            if (Share.get(context, Share.CLIPBOARD)) Clipboard.poll(context)
        }

        fun applyMode(context: Context) {
            if (instance == null) start(context) else context.startForegroundService(Intent(context, KeepAlive::class.java))
        }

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
