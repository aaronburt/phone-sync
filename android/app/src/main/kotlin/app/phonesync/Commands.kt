package app.phonesync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection

object Commands {
    private const val READ_TIMEOUT_MS = 600_000
    private const val STALE_MS = 620_000L
    private const val QUICK_MS = 5_000L
    private const val AWAKE_MS = 15_000L

    private const val RETRY_MS = 60_000L
    private val RETRY = Any()

    private val handler = Handler(Looper.getMainLooper())
    private var listener: Thread? = null
    private var connection: HttpURLConnection? = null
    private var listeningTo: Pc? = null
    private var askedAt = 0L
    private var ack = 0L
    private val done = LinkedHashSet<Long>()
    private const val REMEMBERED = 200

    @Synchronized
    fun ensure(context: Context) {
        val pc = PcStore.get(context)
        if (pc == null || !KeepAlive.running || Share.paused(context)) return
        val stale = SystemClock.elapsedRealtime() - askedAt > STALE_MS
        if (listener?.isAlive == true && listeningTo == pc && !stale) return
        stop()
        listeningTo = pc
        askedAt = SystemClock.elapsedRealtime()
        val app = context.applicationContext
        listener = Thread({ listen(app, pc) }, "phonesync:commands").apply { start() }
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacksAndMessages(RETRY)
        listener = null
        connection?.disconnect()
        connection = null
    }

    @Synchronized
    private fun open(pc: Pc): HttpURLConnection? {
        if (listener != Thread.currentThread()) return null
        askedAt = SystemClock.elapsedRealtime()
        return Seal.connect(pc, "/commands").also { connection = it }
    }

    private fun listen(context: Context, pc: Pc) {
        try {
            while (true) {
                val started = SystemClock.elapsedRealtime()
                val request = open(pc) ?: return
                val commands = fetch(request, pc) ?: return
                if (commands.isEmpty() && SystemClock.elapsedRealtime() - started < QUICK_MS) return
                if (commands.isNotEmpty()) {
                    context.getSystemService(PowerManager::class.java)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:command").acquire(AWAKE_MS)
                }
                for (command in commands) {
                    ack = maxOf(ack, command.getLong("id"))
                    deliver(context, command)
                }
            }
        } catch (e: Exception) {
            retryLater(context, e)
        }
    }

    @Synchronized
    private fun retryLater(context: Context, cause: Exception) {
        if (listener != Thread.currentThread()) return
        SyncLog.add("stopped waiting for the PC: ${cause.message}")
        handler.removeCallbacksAndMessages(RETRY)
        handler.postAtTime({ ensure(context) }, RETRY, SystemClock.uptimeMillis() + RETRY_MS)
    }

    private fun fetch(connection: HttpURLConnection, pc: Pc): List<JSONObject>? {
        try {
            val request = Seal.post(connection, pc.key, "/commands", ack.toString().toByteArray()) {
                connection.readTimeout = READ_TIMEOUT_MS
            }
            if (connection.responseCode != 200) return null
            val sealed = connection.inputStream.use { it.readBytes() }
            val reply = Seal.open(pc.key, Seal.replyContext(request), sealed).toString(Charsets.UTF_8)
            val list = JSONObject(reply).getJSONArray("commands")
            return (0 until list.length()).map { list.getJSONObject(it) }
        } finally {
            connection.disconnect()
        }
    }

    fun deliver(context: Context, command: JSONObject) {
        val id = command.getLong("id")
        synchronized(done) {
            if (!done.add(id)) return
            if (done.size > REMEMBERED) done.remove(done.first())
        }
        handler.post { carryOut(context, command) }
    }

    private fun carryOut(context: Context, command: JSONObject) {
        val type = command.getString("type")
        if (type == "locate" && !Share.paused(context)) {
            SyncLog.add("from the PC: $type")
            Locator.find(context, command.getLong("id"))
            return
        }
        val error = if (Share.paused(context)) {
            "sharing is paused on the phone"
        } else {
            when (type) {
                "dismiss" -> dismiss(context, command.getString("key"), command.getLong("time"))
                "reply" -> reply(context, command.getString("key"), command.getString("text"))
                "ring" -> Ringer.start(context)
                "stop_ring" -> null.also { Ringer.stop(context) }
                "resync" -> null.also { Sender.resendEverything(context) }
                else -> "this phone app is too old for that"
            }
        }
        SyncLog.add("from the PC: $type${error?.let { ", $it" } ?: ""}")
        if (type == "reply" || type == "ring" || type == "locate") {
            val result = JSONObject().put("type", "command_result").put("id", command.getLong("id")).put("ok", error == null)
            Sender.send(context, result.put("error", error ?: ""))
        }
    }
}
