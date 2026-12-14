package app.phonesync

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The only screen: permissions, the chosen PC, and a log of what is being sent. */
class MainActivity : Activity() {
    private lateinit var notificationStatus: TextView
    private lateinit var callLogStatus: TextView
    private lateinit var pcStatus: TextView
    private lateinit var logView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        column.addView(text("PhoneSync", 22f, bold = true))
        column.addView(text("Sends your notifications and call log to a PC on this network. The pairing key is sent over plain HTTP, so use it only on a network you trust.", 13f))

        column.addView(heading("Permissions"))
        notificationStatus = text("", 14f)
        column.addView(notificationStatus)
        column.addView(button("Open notification access settings") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        callLogStatus = text("", 14f)
        column.addView(callLogStatus)
        column.addView(button("Allow call log") {
            requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 1)
        })

        column.addView(heading("PC"))
        pcStatus = text("", 14f)
        column.addView(pcStatus)
        column.addView(text("To pair, open Pair a phone in the PC app and scan its code with your camera.", 13f))

        column.addView(heading("Log"))
        logView = text("", 12f).apply { typeface = Typeface.MONOSPACE }
        column.addView(logView)

        setContentView(ScrollView(this).apply { addView(column) })
        if (savedInstanceState == null) askToPair(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        askToPair(intent)
    }

    override fun onResume() {
        super.onResume()
        SyncLog.onChange = { runOnUiThread { logView.text = SyncLog.text() } }
        refresh()
    }

    override fun onPause() {
        SyncLog.onChange = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        SyncService.instance?.resync()
    }

    private fun refresh() {
        val listeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
        notificationStatus.text = "Notification access: " + if (listeners.contains(packageName)) "allowed" else "NOT allowed"
        val callLogAllowed = checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        callLogStatus.text = "Call log: " + if (callLogAllowed) "allowed" else "NOT allowed"
        val pc = PcStore.get(this)
        pcStatus.text = if (pc == null) "Not paired with a PC" else "Paired with ${pc.host}:${pc.port}"
        logView.text = SyncLog.text()
    }

    /** Handles the link from the PC's QR code. It asks first, because any app or web page can open such a link. */
    private fun askToPair(intent: Intent?) {
        val link = intent?.data?.toString() ?: return
        intent.data = null
        val pc = parsePairingLink(link)
        if (pc == null) {
            SyncLog.add("ignored a link that is not a PhoneSync pairing link")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Pair with this PC?")
            .setMessage("Send your notifications and call log to ${pc.host}?")
            .setPositiveButton("Pair") { _, _ ->
                PcStore.set(this, pc)
                SyncLog.add("paired with ${pc.host}:${pc.port}")
                refresh()
                SyncService.instance?.resync()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun text(content: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = content
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun heading(content: String) = text(content, 16f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
    }
}
