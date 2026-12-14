package app.phonesync

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The last 200 things the app did, shown on the main screen. */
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

    @Synchronized
    fun text(): String = lines.joinToString("\n")
}
