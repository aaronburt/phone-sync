package app.phonesync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object Clipboard {
    private const val MAX_CHARS = 30_000

    private var seen: Long? = null

    fun send(context: Context, text: String) {
        Sender.send(context, JSONObject().put("type", "clipboard").put("text", text.take(MAX_CHARS)))
    }

    fun poll(context: Context) {
        val pc = PcStore.get(context) ?: return
        Sender.background(context) { fetch(context, pc) }
    }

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
                seen = id
            }
        } catch (e: Exception) {
        } finally {
            connection?.disconnect()
        }
    }
}
