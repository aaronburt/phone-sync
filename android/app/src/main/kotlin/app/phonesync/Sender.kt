package app.phonesync

import android.content.Context
import android.os.PowerManager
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

    /** Which run of the PC app answered last, to notice that it was restarted. Only used on the sender thread. */
    private var pcRun: String? = null

    /** Longer than a job can wait and run for when the PC answers; the lock is released as soon as the job ends. */
    private const val AWAKE_MS = 30_000L

    /**
     * Runs something on the sender thread, one thing at a time with the posts. The phone is kept awake until it
     * is done: a notification wakes the phone only briefly, and it could fall asleep before the request goes out.
     */
    fun background(context: Context, job: () -> Unit) {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:send")
        lock.acquire(AWAKE_MS)
        worker.execute {
            try {
                job()
            } finally {
                if (lock.isHeld) lock.release()
            }
        }
    }

    fun send(context: Context, vararg events: JSONObject) {
        val pc = PcStore.get(context)
        if (pc == null) {
            SyncLog.add("not paired with a PC, nothing sent")
            return
        }
        val names = events.joinToString(", ") { it.getString("type") }
        val body = JSONObject().put("events", JSONArray(events.toList())).toString().toByteArray(Charsets.UTF_8)
        background(context) { post(context, pc, names, body) }
    }

    /** The PC may have lost the pictures it was sent (it was closed), so they go again with the next events. */
    private fun forgetPictures(context: Context) {
        Icons.forget()
        Contacts.forget()
        Clipboard.reset(context)
    }

    private fun post(context: Context, pc: Pc, names: String, body: ByteArray) {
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
                // Back after a failure, or a PC that was restarted while the phone was quiet: send everything again.
                val run = connection.getHeaderField("X-PC-Run")
                val restarted = run != null && pcRun != null && run != pcRun
                if (run != null) pcRun = run
                if (restarted) forgetPictures(context)
                if (wasDown || restarted) {
                    wasDown = false
                    SyncService.instance?.resync()
                }
            } else {
                forgetPictures(context)
            }
            val note = if (code == 401) ": the PC refused the key, scan its QR code again" else ""
            // Hellos are frequent; listing each one would bury everything else.
            if (names == "hello" && code in 200..299) SyncLog.heartbeat() else SyncLog.add("$names, ${body.size} B -> $code$note")
        } catch (e: Exception) {
            wasDown = true
            KeepAlive.report(false)
            forgetPictures(context)
            SyncLog.add("$names, ${body.size} B -> failed: ${e.message}")
        } finally {
            connection?.disconnect()
        }
    }
}
