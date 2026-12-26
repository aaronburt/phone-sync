package app.phonesync

import android.content.Context

object Share {
    const val NOTIFICATIONS = "share_notifications"
    const val CALLS = "share_calls"
    const val CONTACTS = "share_contacts"
    const val CLIPBOARD = "share_clipboard"
    private const val PAUSED = "paused"
    private const val ALWAYS_ON = "always_on"

    @Volatile
    var onPauseChange: (() -> Unit)? = null

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context, name: String): Boolean = !paused(context) && stored(context, name)

    fun stored(context: Context, name: String): Boolean = prefs(context).getBoolean(name, name != CLIPBOARD)

    fun set(context: Context, name: String, on: Boolean) {
        prefs(context).edit().putBoolean(name, on).apply()
    }

    fun alwaysOn(context: Context): Boolean = prefs(context).getBoolean(ALWAYS_ON, false)

    fun setAlwaysOn(context: Context, on: Boolean) {
        if (on == alwaysOn(context)) return
        prefs(context).edit().putBoolean(ALWAYS_ON, on).apply()
        SyncLog.add(if (on) "mode: Always On" else "mode: on trigger")
        KeepAlive.applyMode(context)
        SyncService.instance?.resync()
    }

    fun paused(context: Context): Boolean = prefs(context).getBoolean(PAUSED, false)

    fun setPaused(context: Context, on: Boolean) {
        if (on == paused(context)) return
        prefs(context).edit().putBoolean(PAUSED, on).apply()
        SyncLog.add(if (on) "sharing paused" else "sharing resumed")
        KeepAlive.refreshNotification()
        if (on) {
            Commands.stop()
            Relay.stop()
        } else {
            Commands.ensure(context)
            Relay.ensure(context)
        }
        SyncService.instance?.resync()
        onPauseChange?.invoke()
    }
}
