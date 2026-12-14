package app.phonesync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Posts events to the chosen PC, one at a time, on a background thread. */
object Sender {
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var wasDown = false

    fun send(context: Context, vararg events: JSONObject) {
        val pc = PcStore.get(context)
        if (pc == null) {
            SyncLog.add("not paired with a PC, nothing sent")
            return
        }
        val names = events.joinToString(", ") { it.getString("type") }
        val body = JSONObject().put("events", JSONArray(events.toList())).toString().toByteArray(Charsets.UTF_8)
        worker.execute { post(pc, names, body) }
    }

    private fun post(pc: Pc, names: String, body: ByteArray) {
        var connection: HttpURLConnection? = null
        try {
            connection = URL("http://${pc.host}:${pc.port}/events").openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.setFixedLengthStreamingMode(body.size)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer ${pc.key}")
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            if (code in 200..299) {
                // Back after a failure: the PC may have been restarted, so send everything again.
                if (wasDown) {
                    wasDown = false
                    SyncService.instance?.resync()
                }
            } else {
                Icons.forget()
            }
            val note = if (code == 401) ": the PC refused the key, scan its QR code again" else ""
            SyncLog.add("$names, ${body.size} B -> $code$note")
        } catch (e: Exception) {
            wasDown = true
            Icons.forget()
            SyncLog.add("$names, ${body.size} B -> failed: ${e.message}")
        } finally {
            connection?.disconnect()
        }
    }
}
