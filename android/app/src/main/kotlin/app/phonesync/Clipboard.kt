package app.phonesync

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection

object Clipboard {
    private const val MAX_CHARS = 30_000

    private var seen: Long? = null

    fun send(context: Context, text: String) {
        Sender.send(context, JSONObject().put("type", "clipboard").put("text", text.take(MAX_CHARS)))
    }

    fun poll(context: Context) {
        if (Sender.awayFromPc(context)) return
        val pc = PcStore.get(context) ?: return
        Sender.background(context) { fetch(context, pc) }
    }

    fun reset(context: Context) = Sender.background(context) { seen = null }

    fun receive(context: Context, reply: String) {
        if (!Share.get(context, Share.CLIPBOARD) || Share.paused(context) || '\n' !in reply) return
        val id = reply.substringBefore('\n').toLongOrNull() ?: return
        Sender.background(context) {
            if (id > (seen ?: 0)) apply(context, id, reply.substringAfter('\n'))
        }
    }

    private fun apply(context: Context, id: Long, text: String) {
        seen = id
        Handler(Looper.getMainLooper()).post {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PhoneSync", text))
        }
        SyncLog.add("clipboard from the PC, ${text.length} characters")
    }

    private fun fetch(context: Context, pc: Pc) {
        var connection: HttpURLConnection? = null
        try {
            connection = Seal.connect(pc, "/clipboard")
            val request = Seal.post(connection, pc.key, "/clipboard", (seen?.toString() ?: "").toByteArray())
            if (connection.responseCode != 200) return
            val sealed = connection.inputStream.use { it.readBytes() }
            val reply = Seal.open(pc.key, Seal.replyContext(request), sealed).toString(Charsets.UTF_8)
            val id = reply.substringBefore('\n').toLongOrNull() ?: return
            if ('\n' in reply) {
                apply(context, id, reply.substringAfter('\n'))
            } else if (seen == null) {
                seen = id
            }
        } catch (e: Exception) {
        } finally {
            connection?.disconnect()
        }
    }
}
