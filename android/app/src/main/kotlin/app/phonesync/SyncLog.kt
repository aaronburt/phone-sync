package app.phonesync

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The last 200 things the app did, shown on the Activity log screen. Heartbeats only update [lastHeartbeat], so they don't bury the rest. */
object SyncLog {
    private const val MAX_LINES = 200
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Set by the screen while it is visible. Called from any thread. */
    @Volatile
    var onChange: (() -> Unit)? = null

    @Synchronized
    fun add(message: String) {
        lines.addFirst("${clock.format(Date())} $message")
        while (lines.size > MAX_LINES) lines.removeLast()
        onChange?.invoke()
    }

    /** The time the PC last answered a hello, or null if it has not since the app started. */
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
