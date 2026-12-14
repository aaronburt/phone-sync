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
import android.view.View
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.Switch
import android.content.res.Configuration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The only screen: what is shared with the PC, the paired PC, updates, and a log of what is being sent. */
class MainActivity : Activity() {
    private class Colors(dark: Boolean) {
        val bg = if (dark) 0xFF1B1D21.toInt() else 0xFFF7F8FA.toInt()
        val card = if (dark) 0xFF2A2E34.toInt() else 0xFFFFFFFF.toInt()
        val border = if (dark) 0xFF33383F.toInt() else 0xFFE3E7EB.toInt()
        val text = if (dark) 0xFFE8EAED.toInt() else 0xFF1B1F24.toInt()
        val muted = if (dark) 0xFF98A0AA.toInt() else 0xFF59636E.toInt()
        val accent = if (dark) 0xFF4C9AE6.toInt() else 0xFF0F6CBD.toInt()
        val accentText = if (dark) 0xFF0B1520.toInt() else 0xFFFFFFFF.toInt()
        val good = if (dark) 0xFF4CC26B.toInt() else 0xFF1A7F37.toInt()
        val off = if (dark) 0xFF3F454D.toInt() else 0xFFC4CBD3.toInt()
    }

    private lateinit var c: Colors
    private lateinit var pcStatus: TextView
    private lateinit var pcDetail: TextView
    private lateinit var notificationSwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var logView: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var updateUrl: String? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        c = Colors(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        column.addView(text("PhoneSync", 24f, bold = true))
        column.addView(text("Sends your notifications and call log to a PC on this network. The pairing key travels over plain HTTP, so use it only on a network you trust.", 13f, muted = true))

        pcStatus = text("", 16f, bold = true)
        pcDetail = text("", 13f, muted = true)
        column.addView(card("PC", pcStatus, pcDetail))

        notificationSwitch = Switch(this)
        callSwitch = Switch(this)
        column.addView(card(
            "Share with your PC",
            switchRow("Send notifications", "Includes SMS and RCS. Off hides Notifications on the PC", notificationSwitch) { on ->
                Share.set(this, Share.NOTIFICATIONS, on)
                if (on && !notificationAccess()) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                SyncService.instance?.resync()
            },
            switchRow("Send call log", "Recent calls only. Off hides Call log on the PC", callSwitch) { on ->
                Share.set(this, Share.CALLS, on)
                if (on && !callLogAccess()) requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 1)
                SyncService.instance?.resync()
            },
        ))

        updateStatus = text("Version ${versionName()}", 14f)
        updateButton = button("Check") { checkForUpdate() }
        column.addView(card("Updates", updateStatus, updateButton))

        logView = text("", 12f, muted = true).apply { typeface = Typeface.MONOSPACE }
        column.addView(card("Activity", logView))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(c.bg)
            addView(column)
        })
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

    private fun notificationAccess(): Boolean =
        (Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: "").contains(packageName)

    private fun callLogAccess(): Boolean =
        checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        refreshing = true
        notificationSwitch.isChecked = Share.get(this, Share.NOTIFICATIONS) && notificationAccess()
        callSwitch.isChecked = Share.get(this, Share.CALLS) && callLogAccess()
        refreshing = false
        val pc = PcStore.get(this)
        if (pc == null) {
            pcStatus.text = "Not paired"
            pcStatus.setTextColor(c.text)
            pcDetail.text = "Open Pair a phone in the PC app and scan its code with your camera."
        } else {
            pcStatus.text = "Paired"
            pcStatus.setTextColor(c.good)
            pcDetail.text = "${pc.host}:${pc.port}"
        }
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

    private fun text(content: String, size: Float, bold: Boolean = false, muted: Boolean = false) = TextView(this).apply {
        text = content
        textSize = size
        setTextColor(if (muted) c.muted else c.text)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun card(title: String, vararg children: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            setColor(c.card)
            setStroke(dp(1), c.border)
            cornerRadius = dp(16).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) }
        addView(text(title.uppercase(), 12f, bold = true, muted = true))
        children.forEach { addView(it) }
    }

    /** A title and a line of help on the left, a switch on the right. Changes made by the code itself do not count. */
    private fun switchRow(title: String, help: String, toggle: Switch, onChange: (Boolean) -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, dp(8))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 15f, bold = true))
            addView(text(help, 13f, muted = true))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggle.setOnCheckedChangeListener { _, on -> if (!refreshing) onChange(on) }
        addView(toggle)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(c.accentText)
        background = GradientDrawable().apply {
            setColor(c.accent)
            cornerRadius = dp(10).toFloat()
        }
        setOnClickListener { onClick() }
    }
}
