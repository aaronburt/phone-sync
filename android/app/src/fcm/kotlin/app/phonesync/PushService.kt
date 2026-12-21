package app.phonesync

import android.os.PowerManager
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        SyncLog.add("wake-up received")
        if (PcStore.get(this) == null) return
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:push").acquire(WAKE_MS)
        val listener = SyncService.instance
        if (listener != null) listener.resync() else Sender.send(this, helloEvent(this))
    }

    override fun onNewToken(token: String) {
        SyncLog.add("push token: $token")
    }

    private companion object {
        const val WAKE_MS = 10_000L
    }
}
