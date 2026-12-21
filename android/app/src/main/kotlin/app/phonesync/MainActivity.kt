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
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.Switch
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast

/** The main screen: whether the PC is reachable, what is shared with it, and updates. The log is on its own screen. */
class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var pcStatus: TextView
    private lateinit var pcDetail: TextView
    private lateinit var batteryStrip: View
    private lateinit var pauseSwitch: Switch
    private lateinit var notificationSwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var contactSwitch: Switch
    private lateinit var clipboardSwitch: Switch
    private lateinit var triggerChoice: RadioButton
    private lateinit var alwaysChoice: RadioButton
    private lateinit var appsSummary: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var updatePage: String? = null // set once a newer release is found
    private var updateApk: String? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val c = ui.c
        val column = LinearLayout(this)
        column.addView(ui.heading(getString(R.string.app_name)))

        // Status: is the PC there, and the pause switch over everything.
        pcStatus = ui.text("", 18f, medium = true).apply { compoundDrawablePadding = ui.dp(8) }
        pcDetail = ui.text("", 13f, muted = true).apply { setPadding(0, ui.dp(2), 0, 0) }
        val badge = ui.icon(R.drawable.ic_pc, c.accent).apply {
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c.accentSoft)
            }
        }
        val statusLine = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(18), ui.dp(16), ui.dp(16))
            addView(badge, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)).apply { marginEnd = ui.dp(14) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(pcStatus)
                addView(pcDetail)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        pauseSwitch = toggle { on -> Share.setPaused(this, on) }
        column.addView(ui.card(statusLine, ui.switchRow(R.drawable.ic_pause, getString(R.string.pause_title), getString(R.string.pause_help), pauseSwitch)))

        // Only there while Android may stop the app with the screen off.
        batteryStrip = ui.card(
            ui.row(null, getString(R.string.background_restricted), null, ui.text(getString(R.string.background_allow_button), 15f, medium = true).apply { setTextColor(c.warn) }) {
                allowUnrestrictedBattery()
            },
            fill = c.warnSoft,
            border = false,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) }
        }
        column.addView(batteryStrip)

        notificationSwitch = toggle { on ->
            Share.set(this, Share.NOTIFICATIONS, on)
            if (on && !notificationAccess()) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            SyncService.instance?.resync()
        }
        callSwitch = toggle { on ->
            Share.set(this, Share.CALLS, on)
            if (on && !callLogAccess()) requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 1)
            SyncService.instance?.resync()
        }
        contactSwitch = toggle { on ->
            Share.set(this, Share.CONTACTS, on)
            if (on && !Contacts.granted(this)) requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 2)
            SyncService.instance?.resync()
        }
        clipboardSwitch = toggle { on ->
            Share.set(this, Share.CLIPBOARD, on)
            SyncService.instance?.resync() // the hello tells the PC
        }
        val appsRow = ui.row(R.drawable.ic_apps, getString(R.string.apps_title), "", ui.chevron()) { AppsActivity.open(this) }
        appsSummary = ui.help(appsRow)
        column.addView(ui.label(getString(R.string.section_share)))
        column.addView(ui.card(
            ui.switchRow(R.drawable.ic_bell, getString(R.string.share_notifications_title), getString(R.string.share_notifications_help), notificationSwitch),
            appsRow,
            ui.switchRow(R.drawable.ic_call, getString(R.string.share_calls_title), getString(R.string.share_calls_help), callSwitch),
            ui.switchRow(R.drawable.ic_person, getString(R.string.share_contacts_title), getString(R.string.share_contacts_help), contactSwitch),
            ui.switchRow(R.drawable.ic_clipboard, getString(R.string.share_clipboard_title), getString(R.string.share_clipboard_help), clipboardSwitch),
            ui.row(R.drawable.ic_send, getString(R.string.clipboard_send_button), null, iconTint = c.accent, titleColor = c.accent) { sendClipboard() },
        ))

        triggerChoice = RadioButton(this).apply { isClickable = false }
        alwaysChoice = RadioButton(this).apply { isClickable = false }
        column.addView(ui.label(getString(R.string.section_mode)))
        column.addView(ui.card(
            ui.row(null, getString(R.string.mode_trigger_title), getString(R.string.mode_trigger_help), triggerChoice) { chooseMode(false) },
            ui.row(null, getString(R.string.mode_always_title), getString(R.string.mode_always_help), alwaysChoice) { chooseMode(true) },
        ))

        updateButton = ui.pill(getString(R.string.update_check_button)) { checkForUpdate() }
        val updateRow = ui.row(R.drawable.ic_update, getString(R.string.updates_title), getString(R.string.version_label, versionName()), updateButton)
        updateStatus = ui.help(updateRow)
        column.addView(ui.label(getString(R.string.section_app)))
        column.addView(ui.card(
            updateRow,
            ui.row(R.drawable.ic_list, getString(R.string.log_title), getString(R.string.log_help), ui.chevron()) { LogActivity.open(this) },
        ))

        column.addView(ui.text(getString(R.string.http_warning), 12f, muted = true).apply {
            setLineSpacing(0f, 1.2f)
            setPadding(ui.dp(4), ui.dp(20), ui.dp(4), 0)
        })

        setContentView(ui.screen(column))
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
        Share.onPauseChange = { runOnUiThread { refresh() } }
        KeepAlive.onConnectionChange = { runOnUiThread { refresh() } }
        KeepAlive.start(this) // the app is on screen, so Android allows it even if the service was stopped
        KeepAlive.checkIn(this) // so the status at the top is current
        Push.start(this)
        refresh()
    }

    override fun onPause() {
        Share.onPauseChange = null
        KeepAlive.onConnectionChange = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        SyncService.instance?.resync()
    }

    private fun chooseMode(alwaysOn: Boolean) {
        Share.setAlwaysOn(this, alwaysOn)
        refresh()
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
        triggerChoice.isChecked = !Share.alwaysOn(this)
        alwaysChoice.isChecked = Share.alwaysOn(this)
        val turnedOff = Apps.blocked(this).size
        appsSummary.text = if (turnedOff == 0) getString(R.string.apps_summary_all) else resources.getQuantityString(R.plurals.apps_summary_some, turnedOff, turnedOff)
        refreshing = false
        val unrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        batteryStrip.visibility = if (unrestricted) View.GONE else View.VISIBLE
        showStatus()
    }

    /** The top of the screen: not paired, paused, connected, or not reachable, each with its own dot colour. */
    private fun showStatus() {
        val c = ui.c
        val pc = PcStore.get(this)
        val connected = KeepAlive.connected
        val (status, dot) = when {
            pc == null -> R.string.pc_not_paired to c.muted
            Share.paused(this) -> R.string.status_paused to c.warn
            connected == true -> R.string.status_connected to c.good
            connected == false -> R.string.status_unreachable to c.warn
            else -> R.string.status_connecting to c.muted
        }
        pcStatus.setText(status)
        pcStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dot)
            setSize(ui.dp(9), ui.dp(9))
        }, null, null, null)
        pcDetail.text = if (pc == null) getString(R.string.pc_not_paired_detail) else getString(R.string.pc_at, pc.host)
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

    /** A switch that reports the user's changes, not the ones [refresh] makes. */
    private fun toggle(onChange: (Boolean) -> Unit) = Switch(this).apply {
        setOnCheckedChangeListener { _, on -> if (!refreshing) onChange(on) }
    }
}
