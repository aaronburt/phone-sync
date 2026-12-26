package app.phonesync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.Base64
import java.util.concurrent.Executors

object Sender {
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var wasDown = false

    private var pcRun: String? = null

    @Volatile
    private var directFailedAt: Long? = null

    private const val DIRECT_RETRY_MS = 60_000L

    fun awayFromPc(context: Context): Boolean {
        val failed = directFailedAt ?: return false
        return SystemClock.elapsedRealtime() - failed < DIRECT_RETRY_MS && Relay.config(context) != null
    }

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
        val hello = names == "hello"
        val problem = if (!hello && awayFromPc(context)) "not on the PC's network" else direct(context, pc, names, body)
        if (problem == null) return
        if (Relay.config(context) != null) {
            try {
                Relay.publish(context, body, hello)
                KeepAlive.report(true)
                if (hello) SyncLog.heartbeat() else SyncLog.add("$names, ${body.size} B -> relay")
                return
            } catch (e: Exception) {
                SyncLog.add("$names, ${body.size} B -> relay failed: ${e.message}")
            }
        }
        KeepAlive.report(false)
        forgetPictures(context)
        SyncLog.add("$names, ${body.size} B -> $problem")
    }

    private fun direct(context: Context, pc: Pc, names: String, body: ByteArray): String? {
        var connection: HttpURLConnection? = null
        try {
            connection = Seal.connect(pc, "/events")
            val request = Seal.post(connection, pc.key, "/events", body)
            val code = connection.responseCode
            if (code !in 200..299) {
                directFailedAt = SystemClock.elapsedRealtime()
                wasDown = true
                return "$code" + when (code) {
                    401 -> ": the PC refused the key, scan its QR code again"
                    403 -> ": the phone and PC clocks differ by more than 5 minutes"
                    else -> ""
                }
            }
            directFailedAt = null
            KeepAlive.report(true)
            saveRelay(context, pc, request, connection.getHeaderField("X-Relay"))
            Commands.ensure(context)
            Relay.ensure(context)
            val run = connection.getHeaderField("X-PC-Run")
            val restarted = run != null && pcRun != null && run != pcRun
            if (run != null) pcRun = run
            if (restarted) forgetPictures(context)
            if (wasDown || restarted) {
                wasDown = false
                SyncService.instance?.resync()
            }
            if (names == "hello") SyncLog.heartbeat() else SyncLog.add("$names, ${body.size} B -> $code")
            return null
        } catch (e: Exception) {
            directFailedAt = SystemClock.elapsedRealtime()
            wasDown = true
            return "failed: ${e.message}"
        } finally {
            connection?.disconnect()
        }
    }

    private fun saveRelay(context: Context, pc: Pc, request: ByteArray, header: String?) {
        if (header == null) return
        val sealed = Base64.getDecoder().decode(header)
        Relay.save(context, Seal.open(pc.key, Seal.replyContext(request), sealed).toString(Charsets.UTF_8))
    }

    fun retryDirect() {
        directFailedAt = null
    }

    fun resendEverything(context: Context) {
        background(context) {
            forgetPictures(context)
            Handler(Looper.getMainLooper()).post { SyncService.instance?.resync() }
        }
    }
}
