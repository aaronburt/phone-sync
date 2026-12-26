package app.phonesync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONObject

object Ringer {
    private const val CHANNEL_ID = "ring"
    private const val NOTIFICATION_ID = 2
    private const val RING_MS = 60_000L

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    val ringing: Boolean get() = player != null
    private var volumeBefore: Int? = null

    fun start(context: Context, ringMs: Long = RING_MS): String? {
        val app = context.applicationContext
        if (player != null) stop(app)
        val sound = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val next = MediaPlayer()
        try {
            next.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            next.setDataSource(app, sound)
            next.isLooping = true
            next.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            next.prepare()
            next.start()
        } catch (e: Exception) {
            next.release()
            return "the phone could not play its alarm sound"
        }
        player = next
        turnUp(app)
        showStop(app)
        handler.postDelayed({ stop(app) }, ringMs)
        return null
    }

    fun stop(context: Context) {
        val playing = player ?: return
        player = null
        handler.removeCallbacksAndMessages(null)
        playing.release()
        val audio = context.getSystemService(AudioManager::class.java)
        volumeBefore?.let { audio.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) }
        volumeBefore = null
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        Sender.send(context, JSONObject().put("type", "ring_stopped"))
        HomeAssistant.refresh(context)
    }

    private fun turnUp(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java)
        try {
            val before = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            volumeBefore = before
        } catch (e: SecurityException) {
            SyncLog.add("can't turn the alarm volume up: ${e.message}")
        }
    }

    private fun showStop(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.ring_channel), NotificationManager.IMPORTANCE_HIGH)
        channel.setSound(null, null)
        manager.createNotificationChannel(channel)
        val stop = KeepAlive.stopRingIntent(context)
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.ring_title))
            .addAction(Notification.Action.Builder(null, context.getString(R.string.ring_stop), stop).build())
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(stop)
            .setDeleteIntent(stop)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}
