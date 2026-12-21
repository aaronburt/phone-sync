package app.phonesync

import android.content.Context

object Apps {
    private const val BLOCKED = "blocked_apps"

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun blocked(context: Context): Set<String> = prefs(context).getStringSet(BLOCKED, null)?.toSet() ?: emptySet()

    fun allowed(context: Context, packageName: String): Boolean = packageName !in blocked(context)

    fun setAllowed(context: Context, packageName: String, allowed: Boolean) {
        prefs(context).edit().putStringSet(BLOCKED, withAllowed(blocked(context), packageName, allowed)).apply()
    }

    fun withAllowed(blocked: Set<String>, packageName: String, allowed: Boolean): Set<String> =
        if (allowed) blocked - packageName else blocked + packageName
}
