package app.phonesync

import android.content.Context

/** The PC this phone is paired with, and the key that proves it. */
data class Pc(val host: String, val port: Int, val key: String)

/** Kept in the app's private preferences. */
object PcStore {
    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context): Pc? {
        val p = prefs(context)
        val host = p.getString("host", null) ?: return null
        val key = p.getString("key", null) ?: return null
        return Pc(host, p.getInt("port", 0), key)
    }

    fun set(context: Context, pc: Pc) {
        prefs(context).edit().putString("host", pc.host).putInt("port", pc.port).putString("key", pc.key).apply()
    }
}

private val ADDRESS = Regex("""\d{1,3}(\.\d{1,3}){3}""")
private val KEY = Regex("[0-9a-f]{32}")

/**
 * Reads the link in the PC's QR code, `phonesync://pair?h=<IPv4 address>:<port>&k=<32 hex characters>`.
 * Returns null for anything else.
 */
fun parsePairingLink(link: String): Pc? {
    val prefix = "phonesync://pair?"
    if (!link.startsWith(prefix)) return null
    val params = link.removePrefix(prefix).split("&").mapNotNull {
        val pair = it.split("=", limit = 2)
        if (pair.size == 2) pair[0] to pair[1] else null
    }.toMap()
    val address = params["h"]?.split(":") ?: return null
    if (address.size != 2) return null
    val host = address[0]
    val port = address[1].toIntOrNull() ?: return null
    val key = params["k"] ?: return null
    if (!ADDRESS.matches(host) || port !in 1..65535 || !KEY.matches(key)) return null
    return Pc(host, port, key)
}
