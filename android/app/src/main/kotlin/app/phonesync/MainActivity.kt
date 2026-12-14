package app.phonesync

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The only screen: permissions, the chosen PC, and a log of what is being sent. */
class MainActivity : Activity() {
    private lateinit var notificationStatus: TextView
    private lateinit var callLogStatus: TextView
    private lateinit var pcStatus: TextView
    private lateinit var logView: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var updateUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        column.addView(text("PhoneSync", 22f, bold = true))
        column.addView(text("Sends your notifications and call log to a PC on this network. Plain HTTP, no login: use it only on a network you trust.", 13f))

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
        column.addView(button("Find PCs on this network") { findAndPick() })
        column.addView(button("Enter PC address") { enterAddress() })

        column.addView(heading("Updates"))
        updateStatus = text("Version ${versionName()}", 14f)
        column.addView(updateStatus)
        updateButton = button("Check for updates") { checkForUpdate() }
        column.addView(updateButton)

        column.addView(heading("Log"))
        logView = text("", 12f).apply { typeface = Typeface.MONOSPACE }
        column.addView(logView)

        setContentView(ScrollView(this).apply { addView(column) })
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
        pcStatus.text = if (pc == null) "No PC chosen" else "Sending to ${pc.name} (${pc.host}:${pc.port})"
        logView.text = SyncLog.text()
    }

    private fun choose(pc: Pc) {
        PcStore.set(this, pc)
        SyncLog.add("chose PC ${pc.name} ${pc.host}:${pc.port}")
        refresh()
        SyncService.instance?.resync()
    }

    private fun findAndPick() {
        SyncLog.add("looking for PCs...")
        Thread {
            val pcs = findPcs()
            runOnUiThread {
                if (pcs.isEmpty()) {
                    SyncLog.add("no PCs answered. Check both are on the same Wi-Fi, or enter the address.")
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Send to which PC?")
                        .setItems(pcs.map { "${it.name} (${it.host})" }.toTypedArray()) { _, i -> choose(pcs[i]) }
                        .show()
                }
            }
        }.start()
    }

    private fun enterAddress() {
        val input = EditText(this).apply {
            hint = "192.168.1.20"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        AlertDialog.Builder(this)
            .setTitle("PC address")
            .setMessage("IP address, and optionally :port (default $DEFAULT_HTTP_PORT)")
            .setView(input)
            .setPositiveButton("Use") { _, _ ->
                val parts = input.text.toString().trim().split(":")
                val host = parts[0]
                val port = parts.getOrNull(1)?.toIntOrNull() ?: DEFAULT_HTTP_PORT
                if (host.isNotEmpty()) choose(Pc(host, host, port))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun versionName(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: ""

    /** First tap asks GitHub; if there is a newer release, the button then opens its page in the browser. */
    private fun checkForUpdate() {
        val url = updateUrl
        if (url != null) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return
        }
        updateStatus.text = "Checking..."
        val current = versionName()
        Thread {
            val result = runCatching { Update.check(current) }
            runOnUiThread {
                result.onSuccess { newer ->
                    if (newer == null) {
                        updateStatus.text = "Up to date (version $current)"
                    } else {
                        updateStatus.text = "Version ${newer.version} is available"
                        updateButton.text = "Open download page"
                        updateUrl = newer.url
                    }
                }
                result.onFailure { updateStatus.text = "Update check failed: ${it.message}" }
            }
        }.start()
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
