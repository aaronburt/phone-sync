package app.phonesync

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SyncLog {
    private const val MAX_LINES = 200
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    var onChange: (() -> Unit)? = null

    @Synchronized
    fun add(message: String) {
        lines.addFirst("${clock.format(Date())} $message")
        while (lines.size > MAX_LINES) lines.removeLast()
        onChange?.invoke()
    }

    @Volatile
    var lastHeartbeat: String? = null
        private set

    @Synchronized
    fun heartbeat() {
        lastHeartbeat = clock.format(Date())
        onChange?.invoke()
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")
}
