package app.phonesync

import android.content.Context
import java.net.URLDecoder

data class Pc(val host: String, val port: Int, val key: String, val relay: RelayConfig? = null)

object PcStore {
    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context): Pc? {
        val p = prefs(context)
        val host = p.getString("host", null) ?: return null
        val key = p.getString("key", null) ?: return null
        return Pc(host, p.getInt("port", 0), key)
    }

    fun set(context: Context, pc: Pc) {
        val edit = prefs(context).edit().remove("relay").remove("relay_own")
        pc.relay?.let { edit.putString("relay", Relay.json(it).toString()) }
        edit.putString("host", pc.host).putInt("port", pc.port).putString("key", pc.key).apply()
    }

    fun move(context: Context, host: String, port: Int) {
        prefs(context).edit().putString("host", host).putInt("port", port).apply()
    }
}

private val ADDRESS = Regex("""\d{1,3}(\.\d{1,3}){3}""")
private val KEY = Regex("[0-9a-f]{32}")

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
    val key = params["s"] ?: return null
    if (!ADDRESS.matches(host) || port !in 1..65535 || !KEY.matches(key)) return null
    return Pc(host, port, key, parseRelayParams(params))
}

private fun parseRelayParams(params: Map<String, String>): RelayConfig? {
    val (host, port) = parseRelayAddress(params["r"] ?: return null) ?: return null
    val user = decode(params["u"] ?: "") ?: return null
    val password = decode(params["p"] ?: "") ?: return null
    val prefix = parseRelayPrefix(decode(params["t"] ?: "") ?: return null) ?: return null
    return RelayConfig(host, port, user, password, prefix)
}

private fun decode(value: String): String? = try {
    URLDecoder.decode(value, "UTF-8")
} catch (e: IllegalArgumentException) {
    null
}
