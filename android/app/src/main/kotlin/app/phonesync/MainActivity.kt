package app.phonesync

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.net.Uri
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.Switch
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** The only screen: what is shared with the PC, the paired PC, updates, and a log of what is being sent. */
class MainActivity : Activity() {
    private lateinit var c: Colors
    private lateinit var pcStatus: TextView
    private lateinit var pcDetail: TextView
    private lateinit var backgroundStatus: TextView
    private lateinit var backgroundButton: Button
    private lateinit var pauseSwitch: Switch
    private lateinit var notificationSwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var contactSwitch: Switch
    private lateinit var clipboardSwitch: Switch
    private lateinit var appsSummary: TextView
    private lateinit var logView: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var updatePage: String? = null // set once a newer release is found
    private var updateApk: String? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        c = colors()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }
        column.addView(text(getString(R.string.app_name), 24f, bold = true))
        column.addView(text(getString(R.string.intro_summary), 13f, muted = true))

        pcStatus = text("", 16f, bold = true)
        pcDetail = text("", 13f, muted = true)
        column.addView(card(getString(R.string.card_pc), pcStatus, pcDetail))

        pauseSwitch = Switch(this)
        column.addView(card(
            getString(R.string.card_pause),
            switchRow(getString(R.string.pause_title), getString(R.string.pause_help), pauseSwitch) { on -> Share.setPaused(this, on) },
        ))

        backgroundStatus = text("", 13f, muted = true)
        backgroundButton = button(getString(R.string.background_allow_button)) { allowUnrestrictedBattery() }
        column.addView(card(getString(R.string.card_background), backgroundStatus, backgroundButton))

        notificationSwitch = Switch(this)
        callSwitch = Switch(this)
        contactSwitch = Switch(this)
        clipboardSwitch = Switch(this)
        column.addView(card(
            getString(R.string.card_share),
            switchRow(getString(R.string.share_notifications_title), getString(R.string.share_notifications_help), notificationSwitch) { on ->
                Share.set(this, Share.NOTIFICATIONS, on)
                if (on && !notificationAccess()) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                SyncService.instance?.resync()
            },
            switchRow(getString(R.string.share_calls_title), getString(R.string.share_calls_help), callSwitch) { on ->
                Share.set(this, Share.CALLS, on)
                if (on && !callLogAccess()) requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 1)
                SyncService.instance?.resync()
            },
            switchRow(getString(R.string.share_contacts_title), getString(R.string.share_contacts_help), contactSwitch) { on ->
                Share.set(this, Share.CONTACTS, on)
                if (on && !Contacts.granted(this)) requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 2)
                SyncService.instance?.resync()
            },
        ))

        appsSummary = text("", 13f, muted = true)
        column.addView(card(getString(R.string.card_apps), appsSummary, button(getString(R.string.apps_choose_button)) { AppsActivity.open(this) }))

        column.addView(card(
            getString(R.string.card_clipboard),
            switchRow(getString(R.string.share_clipboard_title), getString(R.string.share_clipboard_help), clipboardSwitch) { on ->
                Share.set(this, Share.CLIPBOARD, on)
                SyncService.instance?.resync() // the hello tells the PC
            },
            button(getString(R.string.clipboard_send_button)) { sendClipboard() },
        ))

        updateStatus = text(getString(R.string.version_label, versionName()), 14f)
        updateButton = button(getString(R.string.update_check_button)) { checkForUpdate() }
        column.addView(card(getString(R.string.card_updates), updateStatus, updateButton))

        logView = text("", 12f, muted = true).apply { typeface = Typeface.MONOSPACE }
        column.addView(card(getString(R.string.card_activity), logView))

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(c.bg)
            addView(column)
        }
        scrollView.setOnApplyWindowInsetsListener { _, insets ->
            val (left, top, right, bottom) = systemBarInsets(insets)
            column.setPadding(dp(16) + left, dp(24) + top, dp(16) + right, dp(24) + bottom)
            insets
        }
        setContentView(scrollView)
        if (savedInstanceState == null) askToPair(intent)
        // The notification that shows the background service is running. Without it the service still runs.
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        askToPair(intent)
    }

    override fun onResume() {
        super.onResume()
        SyncLog.onChange = { runOnUiThread { logView.text = SyncLog.text() } }
        Share.onPauseChange = { runOnUiThread { refresh() } }
        KeepAlive.start(this) // the app is on screen, so Android allows it even if the service was stopped
        refresh()
    }

    override fun onPause() {
        SyncLog.onChange = null
        Share.onPauseChange = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        SyncService.instance?.resync()
    }

    /** The app is sideloaded, so the Play Store rule that lint cites does not apply. */
    @SuppressLint("BatteryLife")
    private fun allowUnrestrictedBattery() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }

    private fun notificationAccess(): Boolean =
        (Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: "").contains(packageName)

    private fun callLogAccess(): Boolean =
        checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        refreshing = true
        pauseSwitch.isChecked = Share.paused(this)
        // The switches show what the user chose; pausing does not flip them, so resuming brings back the same set.
        notificationSwitch.isChecked = Share.stored(this, Share.NOTIFICATIONS) && notificationAccess()
        callSwitch.isChecked = Share.stored(this, Share.CALLS) && callLogAccess()
        contactSwitch.isChecked = Share.stored(this, Share.CONTACTS) && Contacts.granted(this)
        clipboardSwitch.isChecked = Share.stored(this, Share.CLIPBOARD)
        val turnedOff = Apps.blocked(this).size
        appsSummary.text = if (turnedOff == 0) getString(R.string.apps_summary_all) else resources.getQuantityString(R.plurals.apps_summary_some, turnedOff, turnedOff)
        refreshing = false
        val unrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        backgroundStatus.setText(if (unrestricted) R.string.background_unrestricted else R.string.background_restricted)
        backgroundButton.visibility = if (unrestricted) View.GONE else View.VISIBLE
        val pc = PcStore.get(this)
        if (pc == null) {
            pcStatus.setText(R.string.pc_not_paired)
            pcStatus.setTextColor(c.text)
            pcDetail.setText(R.string.pc_not_paired_detail)
        } else {
            pcStatus.setText(R.string.pc_paired)
            pcStatus.setTextColor(c.good)
            pcDetail.text = getString(R.string.pc_address, pc.host, pc.port)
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
            .setTitle(R.string.pair_dialog_title)
            .setMessage(getString(R.string.pair_dialog_message, pc.host))
            .setPositiveButton(R.string.pair_action) { _, _ ->
                PcStore.set(this, pc)
                SyncLog.add("paired with ${pc.host}:${pc.port}")
                KeepAlive.start(this)
                refresh()
                SyncService.instance?.resync()
            }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

    /** Reading the clipboard is only allowed while the app is on screen, which is why this is a button. */
    private fun sendClipboard() {
        val text = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        when {
            text.isNullOrEmpty() -> Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_SHORT).show()
            Share.paused(this) -> Toast.makeText(this, R.string.clipboard_paused, Toast.LENGTH_LONG).show()
            !Share.get(this, Share.CLIPBOARD) -> Toast.makeText(this, R.string.clipboard_off, Toast.LENGTH_LONG).show()
            else -> {
                Clipboard.send(this, text)
                Toast.makeText(this, R.string.clipboard_sent, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun versionName(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: ""

    /** First tap asks GitHub; if there is a newer release, the button then installs it (or opens its page when it has no APK). */
    private fun checkForUpdate() {
        val apk = updateApk
        val page = updatePage
        if (apk != null) {
            installUpdate(apk)
            return
        }
        if (page != null) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
            return
        }
        updateStatus.setText(R.string.update_checking)
        val current = versionName()
        Thread {
            val result = runCatching { Update.check(current) }
            runOnUiThread {
                result.onSuccess { newer ->
                    if (newer == null) {
                        updateStatus.text = getString(R.string.update_up_to_date, current)
                    } else {
                        updateStatus.text = getString(R.string.update_available, newer.version)
                        updateButton.setText(if (newer.apk != null) R.string.update_install_button else R.string.update_open_download)
                        updatePage = newer.url
                        updateApk = newer.apk
                    }
                }
                result.onFailure { updateStatus.text = getString(R.string.update_failed, it.message ?: "") }
            }
        }.start()
    }

    /** Android has to allow this app to install apps first; that is a switch in system settings, so send the user there once. */
    private fun installUpdate(apk: String) {
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.update_allow_install, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateStatus.setText(R.string.update_downloading)
        Thread {
            val result = runCatching { Update.install(this, apk) }
            runOnUiThread {
                result.onSuccess { updateStatus.setText(R.string.update_confirm) }
                result.onFailure { updateStatus.text = getString(R.string.update_failed, it.message ?: "") }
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
