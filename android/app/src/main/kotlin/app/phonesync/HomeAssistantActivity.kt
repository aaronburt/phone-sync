package app.phonesync

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class HomeAssistantActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var address: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var deviceName: EditText
    private lateinit var use: Switch
    private lateinit var status: TextView
    private lateinit var appsSummary: TextView
    private lateinit var controlSwitches: Map<Control, Switch>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val column = LinearLayout(this)
        column.addView(ui.heading(getString(R.string.ha_title), back = true))
        column.addView(ui.card(
            ui.text(getString(R.string.ha_warning), 14f).apply { setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14)) },
            fill = ui.c.warnSoft,
            border = false,
        ))

        use = Switch(this).apply { isChecked = HomeAssistant.enabled(context) }
        use.setOnCheckedChangeListener { _, on ->
            if (on == HomeAssistant.enabled(this)) return@setOnCheckedChangeListener
            if (on && !save()) use.isChecked = false else HomeAssistant.setEnabled(this, on)
        }
        val useRow = ui.switchRow(R.drawable.ic_home, getString(R.string.ha_use), getString(R.string.ha_use_help), use)
        status = ui.text("", 13f, muted = true).apply { setPadding(ui.dp(4), ui.dp(10), ui.dp(4), 0) }
        column.addView(ui.gap(12))
        column.addView(ui.card(useRow))
        column.addView(status)

        address = ui.field(R.id.ha_address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        user = ui.field(R.id.ha_user, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        password = ui.field(R.id.ha_password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        deviceName = ui.field(R.id.ha_name, InputType.TYPE_CLASS_TEXT)
        address.setHint(R.string.connection_relay_address_hint)
        HomeAssistant.server(this)?.let {
            address.setText(getString(R.string.connection_relay_url, it.host, it.port))
            user.setText(it.user)
            password.setText(it.password)
        }
        deviceName.setText(HomeAssistant.name(this))
        column.addView(ui.label(getString(R.string.ha_server)))
        val rows = mutableListOf(
            ui.formRow(getString(R.string.ha_address), address),
            ui.formRow(getString(R.string.connection_user), user),
            ui.formRow(getString(R.string.connection_password), password),
            ui.formRow(getString(R.string.ha_device_name), deviceName),
        )
        Relay.config(this)?.let { relay ->
            rows.add(ui.row(null, getString(R.string.ha_copy_relay), null, titleColor = ui.c.accent) {
                address.setText(getString(R.string.connection_relay_url, relay.host, relay.port))
            })
        }
        rows.add(ui.actionRow(getString(R.string.ha_server_help), ui.pill(getString(R.string.save_action)) {
            if (save()) Toast.makeText(this, R.string.connection_saved, Toast.LENGTH_SHORT).show()
        }))
        column.addView(ui.card(*rows.toTypedArray()))

        val forward = Switch(this).apply { isChecked = HomeAssistant.forwards(context) }
        forward.setOnCheckedChangeListener { _, on ->
            HomeAssistant.setForwards(this, on)
            val access = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: ""
            if (on && !access.contains(packageName)) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val appsRow = ui.row(R.drawable.ic_apps, getString(R.string.ha_apps), "", ui.chevron()) { AppsActivity.open(this, homeAssistant = true) }
        appsSummary = ui.help(appsRow).apply { visibility = View.VISIBLE }
        column.addView(ui.label(getString(R.string.ha_notifications)))
        column.addView(ui.card(
            ui.switchRow(R.drawable.ic_bell, getString(R.string.ha_forward), getString(R.string.ha_forward_help), forward),
            appsRow,
        ))

        column.addView(ui.label(getString(R.string.ha_controls)))
        controlSwitches = Control.entries.associateWith { control ->
            Switch(this).apply {
                isChecked = HomeAssistant.allows(context, control)
                setOnCheckedChangeListener { _, on ->
                    if (on != HomeAssistant.allows(context, control)) HomeAssistant.setAllows(context, control, on)
                }
            }
        }
        column.addView(ui.card(*controlSwitches.map { (control, toggle) ->
            ui.row(null, getString(control.title), null, toggle) { toggle.toggle() }
        }.toTypedArray()))
        column.addView(ui.text(getString(R.string.ha_controls_help), 12f, muted = true).apply {
            setPadding(ui.dp(4), ui.dp(12), ui.dp(4), 0)
        })

        column.addView(ui.label(getString(R.string.ha_satellite)))
        column.addView(ui.card(
            ui.row(null, getString(R.string.ha_take_over), getString(R.string.ha_take_over_help), titleColor = ui.c.accent) { findSatellite() },
            ui.row(null, getString(R.string.ha_remove), getString(R.string.ha_remove_help), titleColor = ui.c.warn) { confirmRemove() },
        ))

        column.addView(ui.label(getString(R.string.ha_sensors)))
        column.addView(ui.card(*Sensor.entries.map { sensor ->
            val toggle = Switch(this).apply {
                isChecked = HomeAssistant.sends(context, sensor)
                setOnCheckedChangeListener { _, on -> HomeAssistant.setSends(context, sensor, on) }
            }
            ui.row(null, getString(sensor.title), null, toggle) { toggle.toggle() }
        }.toTypedArray()))
        setContentView(ui.screen(column))
    }

    override fun onResume() {
        super.onResume()
        HomeAssistant.onStatusChange = { runOnUiThread { status.text = HomeAssistant.summary(this) } }
        status.text = HomeAssistant.summary(this)
        val count = HomeAssistant.apps(this).size
        appsSummary.text = if (count == 0) getString(R.string.ha_apps_none) else resources.getQuantityString(R.plurals.ha_apps_count, count, count)
        HomeAssistant.update(this)
    }

    override fun onPause() {
        HomeAssistant.onStatusChange = null
        super.onPause()
    }

    private fun findSatellite() {
        if (!save()) return
        Toast.makeText(this, R.string.ha_searching, Toast.LENGTH_SHORT).show()
        HomeAssistant.findSatellites(this) { result ->
            runOnUiThread { if (!isFinishing) choose(result) }
        }
    }

    private fun choose(result: Result<List<HaDevice>>) {
        val devices = result.getOrNull()
        if (devices.isNullOrEmpty()) {
            val reason = result.exceptionOrNull()?.message ?: getString(R.string.ha_none_found)
            AlertDialog.Builder(this).setMessage(reason).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.ha_choose)
            .setItems(devices.map { getString(R.string.ha_device_label, it.name, it.id) }.toTypedArray()) { _, at ->
                HomeAssistant.takeOver(this, devices[at])
                deviceName.setText(devices[at].name)
                devices[at].controls.forEach { controlSwitches.getValue(it).isChecked = true }
            }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

    private fun confirmRemove() {
        AlertDialog.Builder(this)
            .setTitle(R.string.ha_remove)
            .setMessage(R.string.ha_remove_confirm)
            .setPositiveButton(R.string.ha_remove) { _, _ ->
                use.isChecked = false
                HomeAssistant.remove(this)
            }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

    private fun save(): Boolean {
        val parsed = parseRelayAddress(address.text.toString().trim())
        address.error = if (parsed == null) getString(R.string.connection_bad_relay) else null
        if (parsed == null) return false
        val server = HaServer(parsed.first, parsed.second, user.text.toString().trim(), password.text.toString())
        HomeAssistant.save(this, server, deviceName.text.toString().trim())
        return true
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, HomeAssistantActivity::class.java))
    }
}
