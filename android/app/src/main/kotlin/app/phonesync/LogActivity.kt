package app.phonesync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import android.widget.TextView

/** What the app has sent and done lately, for troubleshooting. Failures are shown in red. */
class LogActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var heartbeat: TextView
    private lateinit var log: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        heartbeat = ui.text("", 14f, muted = true).apply { setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14)) }
        log = ui.text("", 12f, muted = true).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.3f)
            setTextIsSelectable(true)
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        val column = LinearLayout(this)
        column.addView(ui.heading(getString(R.string.log_title), back = true))
        column.addView(ui.card(heartbeat))
        column.addView(ui.gap(12))
        column.addView(ui.card(log))
        setContentView(ui.screen(column))
    }

    override fun onResume() {
        super.onResume()
        SyncLog.onChange = { runOnUiThread { show() } }
        show()
    }

    override fun onPause() {
        SyncLog.onChange = null
        super.onPause()
    }

    private fun show() {
        val last = SyncLog.lastHeartbeat
        heartbeat.text = if (last == null) getString(R.string.log_no_heartbeat) else getString(R.string.log_heartbeat, last)
        val text = SyncLog.text()
        if (text.isEmpty()) {
            log.setText(R.string.log_empty)
            return
        }
        val styled = SpannableStringBuilder(text)
        var start = 0
        for (line in text.split('\n')) {
            if ("failed" in line || "refused" in line) {
                styled.setSpan(ForegroundColorSpan(ui.c.bad), start, start + line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            start += line.length + 1
        }
        log.text = styled
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, LogActivity::class.java))
    }
}
