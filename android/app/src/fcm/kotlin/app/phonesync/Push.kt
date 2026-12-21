package app.phonesync

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

object Push {
    const val APK_PREFIX = "phonesync-fcm-android-v"

    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        if (FirebaseApp.getApps(context).isEmpty()) {
            SyncLog.add("push: this build has no Firebase config")
            return
        }
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                SyncLog.add("push token: ${task.result}")
            } else {
                started = false
                SyncLog.add("push registration failed: ${task.exception?.message}")
            }
        }
    }
}
