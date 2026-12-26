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

class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var pcStatus: TextView
    private lateinit var pcDetail: TextView
    private lateinit var batteryStrip: View
    private lateinit var connectionRow: View
    private lateinit var pauseSwitch: Switch
    private lateinit var notificationSwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var contactSwitch: Switch
    private lateinit var clipboardSwitch: Switch
    private lateinit var locationSwitch: Switch
    private lateinit var autoChoice: RadioButton
    private lateinit var triggerChoice: RadioButton
    private lateinit var alwaysChoice: RadioButton
    private lateinit var appsSummary: TextView
    private lateinit var updateStatus: TextView
    private lateinit var updateButton: Button
    private var updatePage: String? = null
    private var updateApk: String? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val c = ui.c
        val column = LinearLayout(this)
        column.addView(ui.heading(getString(R.string.app_name)))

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
        connectionRow = ui.row(R.drawable.ic_pc, getString(R.string.connection_title), getString(R.string.connection_help), ui.chevron()) { ConnectionActivity.open(this) }
        column.addView(ui.card(statusLine, connectionRow, ui.switchRow(R.drawable.ic_pause, getString(R.string.pause_title), getString(R.string.pause_help), pauseSwitch)))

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
            SyncService.instance?.resync()
        }
        locationSwitch = toggle { on ->
            Share.set(this, Share.LOCATION, on)
            if (on && !Locator.granted(this)) askForLocation()
            SyncService.instance?.resync()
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
            ui.switchRow(R.drawable.ic_location, getString(R.string.share_location_title), getString(R.string.share_location_help), locationSwitch),
            ui.row(R.drawable.ic_send, getString(R.string.clipboard_send_button), null, iconTint = c.accent, titleColor = c.accent) { sendClipboard() },
        ))

        autoChoice = RadioButton(this).apply { isClickable = false }
        triggerChoice = RadioButton(this).apply { isClickable = false }
        alwaysChoice = RadioButton(this).apply { isClickable = false }
        column.addView(ui.label(getString(R.string.section_mode)))
        column.addView(ui.card(
            ui.row(null, getString(R.string.mode_auto_title), getString(R.string.mode_auto_help), autoChoice) { chooseMode(Mode.AUTO) },
            ui.row(null, getString(R.string.mode_trigger_title), getString(R.string.mode_trigger_help), triggerChoice) { chooseMode(Mode.TRIGGER) },
            ui.row(null, getString(R.string.mode_always_title), getString(R.string.mode_always_help), alwaysChoice) { chooseMode(Mode.ALWAYS) },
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
        KeepAlive.start(this)
        KeepAlive.checkIn(this)
        refresh()
    }

    override fun onPause() {
        Share.onPauseChange = null
        KeepAlive.onConnectionChange = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == BACKGROUND_LOCATION_REQUEST && Build.VERSION.SDK_INT >= 29 && grantResults.isNotEmpty() && !Locator.granted(this) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        ) {
            openAppSettings()
        }
        if (requestCode == LOCATION_REQUEST && grantResults.isNotEmpty()) {
            when {
                Locator.foregroundGranted(this) -> if (!Locator.granted(this)) askForBackgroundLocation()
                !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION) -> openAppSettings()
            }
        }
        refresh()
        SyncService.instance?.resync()
    }

    private fun askForLocation() {
        if (Locator.foregroundGranted(this)) {
            askForBackgroundLocation()
        } else {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), LOCATION_REQUEST)
        }
    }

    private fun askForBackgroundLocation() {
        if (Build.VERSION.SDK_INT < 29) return
        AlertDialog.Builder(this)
            .setTitle(R.string.location_dialog_title)
            .setMessage(R.string.location_dialog_message)
            .setPositiveButton(R.string.location_dialog_action) { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), BACKGROUND_LOCATION_REQUEST)
            }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun chooseMode(mode: Mode) {
        Share.setMode(this, mode)
        refresh()
    }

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
        notificationSwitch.isChecked = Share.stored(this, Share.NOTIFICATIONS) && notificationAccess()
        callSwitch.isChecked = Share.stored(this, Share.CALLS) && callLogAccess()
        contactSwitch.isChecked = Share.stored(this, Share.CONTACTS) && Contacts.granted(this)
        clipboardSwitch.isChecked = Share.stored(this, Share.CLIPBOARD)
        locationSwitch.isChecked = Share.stored(this, Share.LOCATION) && Locator.granted(this)
        val mode = Share.mode(this)
        autoChoice.isChecked = mode == Mode.AUTO
        triggerChoice.isChecked = mode == Mode.TRIGGER
        alwaysChoice.isChecked = mode == Mode.ALWAYS
        val turnedOff = Apps.blocked(this).size
        appsSummary.text = if (turnedOff == 0) getString(R.string.apps_summary_all) else resources.getQuantityString(R.plurals.apps_summary_some, turnedOff, turnedOff)
        refreshing = false
        val unrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        batteryStrip.visibility = if (unrestricted) View.GONE else View.VISIBLE
        showStatus()
    }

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
        connectionRow.visibility = if (pc == null) View.GONE else View.VISIBLE
        pcDetail.text = if (pc == null) getString(R.string.pc_not_paired_detail) else getString(R.string.pc_at, pc.host)
    }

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
                Relay.stop()
                SyncLog.add("paired with ${pc.host}:${pc.port}")
                KeepAlive.start(this)
                refresh()
                SyncService.instance?.resync()
            }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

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

    private fun toggle(onChange: (Boolean) -> Unit) = Switch(this).apply {
        setOnCheckedChangeListener { _, on -> if (!refreshing) onChange(on) }
    }

    private companion object {
        const val LOCATION_REQUEST = 4
        const val BACKGROUND_LOCATION_REQUEST = 5
    }
}
