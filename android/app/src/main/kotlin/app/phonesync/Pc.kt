package app.phonesync

import android.content.Context
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

const val DISCOVERY_PORT = 47820
const val DEFAULT_HTTP_PORT = 47821

data class Pc(val name: String, val host: String, val port: Int)

/** The PC the user picked. Kept in the app's private preferences. */
object PcStore {
    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun get(context: Context): Pc? {
        val p = prefs(context)
        val host = p.getString("host", null) ?: return null
        return Pc(p.getString("name", host) ?: host, host, p.getInt("port", DEFAULT_HTTP_PORT))
    }

    fun set(context: Context, pc: Pc) {
        prefs(context).edit().putString("name", pc.name).putString("host", pc.host).putInt("port", pc.port).apply()
    }
}

/**
 * Broadcasts `PHONESYNC?` and collects the `PHONESYNC! <name> <port>` replies for two seconds.
 * Blocks, so call it from a background thread.
 */
fun findPcs(): List<Pc> {
    val found = LinkedHashMap<String, Pc>()
    try {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            val probe = "PHONESYNC?".toByteArray()
            socket.send(DatagramPacket(probe, probe.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT))
            val deadline = System.currentTimeMillis() + 2000
            val buffer = ByteArray(128)
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                socket.soTimeout = left.toInt()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: java.net.SocketTimeoutException) {
                    break
                }
                val parts = String(packet.data, 0, packet.length).split(" ")
                if (parts.size == 3 && parts[0] == "PHONESYNC!") {
                    val port = parts[2].toIntOrNull() ?: continue
                    val host = packet.address.hostAddress ?: continue
                    found[host] = Pc(parts[1], host, port)
                }
            }
        }
    } catch (e: Exception) {
        SyncLog.add("find PCs failed: ${e.message}")
    }
    return found.values.toList()
}
