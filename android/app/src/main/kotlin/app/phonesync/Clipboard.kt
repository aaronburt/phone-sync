package app.phonesync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The clipboard, both ways. The PC's text arrives by asking the PC: every few seconds in Always On, else
 * when the screen comes on (the PC never connects to the phone). Going to the PC, text has to be handed over by the user (the Share menu, or the
 * button in the app), because Android does not let an app in the background read the clipboard.
 */
object Clipboard {
    private const val MAX_CHARS = 30_000

    /** The id of the PC clipboard text this phone has already seen. Only used on the sender thread. */
    private var seen: Long? = null

    fun send(context: Context, text: String) {
        Sender.send(context, JSONObject().put("type", "clipboard").put("text", text.take(MAX_CHARS)))
    }

    /** Asks the PC if it has new clipboard text, and puts it on this phone's clipboard. */
    fun poll(context: Context) {
        val pc = PcStore.get(context) ?: return
        Sender.background(context) { fetch(context, pc) }
    }

    /** Next time the PC is asked, its current text counts as old. */
    fun reset(context: Context) = Sender.background(context) { seen = null }

    private fun fetch(context: Context, pc: Pc) {
        var connection: HttpURLConnection? = null
        try {
            val after = seen?.let { "?after=$it" } ?: ""
            connection = URL("http://${pc.host}:${pc.port}/clipboard$after").openConnection() as HttpURLConnection
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.setRequestProperty("Authorization", "Bearer ${pc.key}")
            val code = connection.responseCode
            val id = connection.getHeaderField("X-Clip-Id")?.toLongOrNull()
            if (code == 200 && id != null) {
                val text = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
                seen = id
                Handler(Looper.getMainLooper()).post {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PhoneSync", text))
                }
                SyncLog.add("clipboard from the PC, ${text.length} characters")
            } else if (code == 204 && id != null && seen == null) {
                seen = id // the first answer only says where the PC is now
            }
        } catch (e: Exception) {
            // The PC is off or away. Sending events reports that; asking again in a few seconds is enough.
        } finally {
            connection?.disconnect()
        }
    }
}
