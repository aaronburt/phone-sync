package app.phonesync

import android.content.Context

/** What this phone chooses to send to the PC. Both are on until the user turns them off. */
object Share {
    const val NOTIFICATIONS = "share_notifications"
    const val CALLS = "share_calls"

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context, name: String): Boolean = prefs(context).getBoolean(name, true)

    fun set(context: Context, name: String, on: Boolean) {
        prefs(context).edit().putBoolean(name, on).apply()
    }
}
