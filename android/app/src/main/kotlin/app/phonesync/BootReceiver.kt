package app.phonesync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the background service after the phone restarts and after the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) KeepAlive.start(context)
    }
}
