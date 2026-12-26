package app.phonesync

import android.content.Context
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.Executors

object Sender {
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var wasDown = false

    private var pcRun: String? = null

    private const val AWAKE_MS = 30_000L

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

    private fun forgetPictures(context: Context) {
        Icons.forget()
        Contacts.forget()
        Clipboard.reset(context)
    }

    private fun post(context: Context, pc: Pc, names: String, body: ByteArray) {
        var connection: HttpURLConnection? = null
        try {
            connection = Seal.connect(pc, "/events")
            Seal.post(connection, pc.key, "/events", body)
            val code = connection.responseCode
            KeepAlive.report(code in 200..299)
            if (code in 200..299) {
                Commands.ensure(context)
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
            val note = when (code) {
                401 -> ": the PC refused the key, scan its QR code again"
                403 -> ": the phone and PC clocks differ by more than 5 minutes"
                else -> ""
            }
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
