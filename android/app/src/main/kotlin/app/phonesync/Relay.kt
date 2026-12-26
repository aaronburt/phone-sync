package app.phonesync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONObject

object Relay {
    private const val RETRY_MS = 60_000L
    private const val AWAKE_MS = 15_000L
    private const val KEPT_LIFE_S = 7 * 24 * 60 * 60
    private const val HELLO_LIFE_S = 120

    private val handler = Handler(Looper.getMainLooper())
    private var session: RelaySession? = null
    private var opening = false

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun config(context: Context): RelayConfig? =
        parse(prefs(context).getString("relay_own", null) ?: prefs(context).getString("relay", null))

    fun isOwn(context: Context): Boolean = prefs(context).contains("relay_own")

    private fun parse(saved: String?): RelayConfig? {
        val json = JSONObject(saved ?: return null)
        if (!json.has("host")) return null
        return RelayConfig(
            json.getString("host"), json.getInt("port"), json.getString("user"),
            json.getString("password"), json.getString("prefix"),
        )
    }

    fun json(config: RelayConfig): JSONObject = JSONObject()
        .put("host", config.host).put("port", config.port).put("user", config.user)
        .put("password", config.password).put("prefix", config.prefix)

    fun save(context: Context, json: String) {
        if (prefs(context).getString("relay", "{}") == json) return
        prefs(context).edit().putString("relay", json).apply()
        if (isOwn(context)) return
        SyncLog.add(if (config(context) == null) "relay turned off by the PC" else "relay set up by the PC")
        stop()
        ensure(context)
    }

    fun saveOwn(context: Context, own: RelayConfig?) {
        if (own == parse(prefs(context).getString("relay", null))) {
            usePc(context)
            return
        }
        val json = if (own == null) JSONObject() else json(own)
        prefs(context).edit().putString("relay_own", json.toString()).apply()
        SyncLog.add(if (own == null) "relay turned off on this phone" else "relay set up on this phone")
    }

    fun usePc(context: Context) {
        if (!isOwn(context)) return
        prefs(context).edit().remove("relay_own").apply()
        SyncLog.add("relay settings come from the PC again")
    }

    fun ensure(context: Context) {
        if (!KeepAlive.running || Share.paused(context) || config(context) == null) return
        synchronized(this) {
            if (opening || session?.alive == true) return
            opening = true
        }
        val app = context.applicationContext
        Thread({
            try {
                connect(app)
            } catch (e: Exception) {
                SyncLog.add("can't reach the relay: ${e.message}")
                retryLater(app)
            } finally {
                synchronized(this) { opening = false }
            }
        }, "phonesync:relay-connect").start()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        val old = synchronized(this) { session.also { session = null } }
        old?.close("stopped")
    }

    fun publish(context: Context, body: ByteArray, hello: Boolean) {
        val life = if (hello) HELLO_LIFE_S else KEPT_LIFE_S
        val text = body.toString(Charsets.UTF_8)
        try {
            send(context, text, life, !hello)
        } catch (e: Exception) {
            send(context, text, life, !hello)
        }
    }

    private fun send(context: Context, body: String, lifeSeconds: Int, keep: Boolean) {
        val current = connect(context)
        val sent = next(context, "relay_sent")
        val expires = sent + lifeSeconds * 1000L
        current.publish(RelayWire.seal(current.key, RelayWire.TO_PC, sent, expires, "events", body), lifeSeconds, keep)
    }

    @Synchronized
    private fun next(context: Context, name: String): Long {
        val value = maxOf(System.currentTimeMillis(), prefs(context).getLong(name, 0) + 1)
        prefs(context).edit().putLong(name, value).apply()
        return value
    }

    private fun connect(context: Context): RelaySession {
        val config = config(context) ?: throw IllegalStateException("no relay set up")
        val key = PcStore.get(context)?.key ?: throw IllegalStateException("not paired")
        synchronized(connecting) {
            val old = synchronized(this) { session }
            if (old != null && old.alive && old.config == config && old.key == key) return old
            old?.close("replaced")
            val app = context.applicationContext
            val fresh = RelaySession(config, key, { receive(app, it) }, { gone, reason -> closed(app, gone, reason) })
            synchronized(this) { session = fresh }
            fresh.open()
            return fresh
        }
    }

    private val connecting = Any()

    private fun closed(context: Context, gone: RelaySession, reason: String) {
        synchronized(this) {
            if (session !== gone) return
            session = null
        }
        SyncLog.add("relay connection closed: $reason")
        retryLater(context)
    }

    private fun retryLater(context: Context) {
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ ensure(context) }, RETRY_MS)
    }

    private fun receive(context: Context, message: RelayMessage) {
        synchronized(this) {
            if (message.sent <= prefs(context).getLong("relay_seen", 0)) return
            prefs(context).edit().putLong("relay_seen", message.sent).apply()
        }
        if (message.expires < System.currentTimeMillis()) return
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:relay").acquire(AWAKE_MS)
        when (message.kind) {
            "commands" -> {
                val list = JSONObject(message.body).getJSONArray("commands")
                for (i in 0 until list.length()) Commands.deliver(context, list.getJSONObject(i))
            }
            "clipboard" -> Clipboard.receive(context, message.body)
        }
    }
}
