package app.phonesync

import android.content.Context

/**
 * What this phone chooses to share with the PC. Everything but the clipboard is on until the user turns it off.
 * Pausing is the master switch over all of it: while paused, [get] says no to everything, so every part of the
 * app that checks it stops sending, and the PC is told (the hello carries `paused`).
 */
object Share {
    const val NOTIFICATIONS = "share_notifications"
    const val CALLS = "share_calls"
    const val CONTACTS = "share_contacts"
    const val CLIPBOARD = "share_clipboard"
    private const val PAUSED = "paused"

    /** Set by the screen while it is visible, so the pause switch follows the one in the notification. */
    @Volatile
    var onPauseChange: (() -> Unit)? = null

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    /** Whether this is being shared right now: the user's choice, and not paused. */
    fun get(context: Context, name: String): Boolean = !paused(context) && stored(context, name)

    /** The user's own choice, as the switches show it, whether or not sharing is paused. */
    fun stored(context: Context, name: String): Boolean = prefs(context).getBoolean(name, name != CLIPBOARD)

    fun set(context: Context, name: String, on: Boolean) {
        prefs(context).edit().putBoolean(name, on).apply()
    }

    fun paused(context: Context): Boolean = prefs(context).getBoolean(PAUSED, false)

    /** Pauses or resumes everything. The PC is told straight away: pausing makes it drop what it shows. */
    fun setPaused(context: Context, on: Boolean) {
        if (on == paused(context)) return
        prefs(context).edit().putBoolean(PAUSED, on).apply()
        SyncLog.add(if (on) "sharing paused" else "sharing resumed")
        KeepAlive.refreshNotification()
        SyncService.instance?.resync()
        onPauseChange?.invoke()
    }
}
