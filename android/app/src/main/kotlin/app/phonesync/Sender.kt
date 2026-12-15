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

    /** Runs something on the sender thread, one thing at a time with the posts. */
    fun background(job: () -> Unit) {
        worker.execute(job)
    }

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

    /** The PC may have lost the pictures it was sent (it was closed), so they go again with the next events. */
    private fun forgetPictures() {
        Icons.forget()
        Contacts.forget()
        Clipboard.reset()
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
            KeepAlive.report(code in 200..299)
            if (code in 200..299) {
                // Back after a failure: the PC may have been restarted, so send everything again.
                if (wasDown) {
                    wasDown = false
                    SyncService.instance?.resync()
                }
            } else {
                forgetPictures()
            }
            val note = if (code == 401) ": the PC refused the key, scan its QR code again" else ""
            // The hello goes every 30 seconds; listing each one would bury everything else.
            if (names == "hello" && code in 200..299) SyncLog.heartbeat() else SyncLog.add("$names, ${body.size} B -> $code$note")
        } catch (e: Exception) {
            wasDown = true
            KeepAlive.report(false)
            forgetPictures()
            SyncLog.add("$names, ${body.size} B -> failed: ${e.message}")
        } finally {
            connection?.disconnect()
        }
    }
}
