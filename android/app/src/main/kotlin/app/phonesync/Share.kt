package app.phonesync

import android.content.Context

object Share {
    const val NOTIFICATIONS = "share_notifications"
    const val CALLS = "share_calls"
    const val CONTACTS = "share_contacts"
    const val CLIPBOARD = "share_clipboard"
    private const val PAUSED = "paused"
    private const val ALWAYS_ON = "always_on"
    private const val MODE = "power_mode"

    @Volatile
    var onPauseChange: (() -> Unit)? = null

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context, name: String): Boolean = !paused(context) && stored(context, name)

    fun stored(context: Context, name: String): Boolean = prefs(context).getBoolean(name, name != CLIPBOARD)

    fun set(context: Context, name: String, on: Boolean) {
        prefs(context).edit().putBoolean(name, on).apply()
    }

    fun mode(context: Context): Mode {
        val saved = prefs(context).getString(MODE, null)
        return Mode.entries.firstOrNull { it.name == saved }
            ?: if (prefs(context).getBoolean(ALWAYS_ON, false)) Mode.ALWAYS else Mode.TRIGGER
    }

    fun setMode(context: Context, mode: Mode) {
        if (mode == mode(context)) return
        prefs(context).edit().putString(MODE, mode.name).apply()
        SyncLog.add(
            when (mode) {
                Mode.AUTO -> "mode: Automatic"
                Mode.TRIGGER -> "mode: on trigger"
                Mode.ALWAYS -> "mode: Always On"
            },
        )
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
            HomeAssistantLink.stop()
            Ringer.stop(context)
        } else {
            HomeAssistant.update(context)
            Commands.ensure(context)
            Relay.ensure(context)
        }
        SyncService.instance?.resync()
        onPauseChange?.invoke()
    }
}
