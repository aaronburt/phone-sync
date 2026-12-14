package app.phonesync

import android.content.Context

/** What this phone chooses to share with the PC. Everything but the clipboard is on until the user turns it off. */
object Share {
    const val NOTIFICATIONS = "share_notifications"
    const val CALLS = "share_calls"
    const val CONTACTS = "share_contacts"
    const val CLIPBOARD = "share_clipboard"

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context, name: String): Boolean = prefs(context).getBoolean(name, name != CLIPBOARD)

    fun set(context: Context, name: String, on: Boolean) {
        prefs(context).edit().putBoolean(name, on).apply()
    }
}
