package app.phonesync

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.security.KeyChain
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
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
    private lateinit var permissionCard: View
    private lateinit var locationRow: View
    private lateinit var backgroundRow: View
    private lateinit var phoneRow: View
    private lateinit var calls: Switch
    private lateinit var admin: Switch
    private lateinit var clientSummary: TextView
    private lateinit var authoritySummary: TextView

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
        permissionCard = ui.card(
            *listOf(
                ui.row(null, getString(R.string.ha_allow_location), null, titleColor = ui.c.accent) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 1)
                }.also { locationRow = it },
                ui.row(null, getString(R.string.ha_allow_background), null, titleColor = ui.c.accent) {
                    if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
                }.also { backgroundRow = it },
                ui.row(null, getString(R.string.ha_allow_phone), null, titleColor = ui.c.accent) {
                    requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 3)
                }.also { phoneRow = it },
            ).toTypedArray(),
        )
        column.addView(ui.gap(12))
        column.addView(permissionCard)

        val minutes = listOf(1, 5, 15)
        val choices = minutes.map { RadioButton(this).apply { isClickable = false; isChecked = HomeAssistant.minutes(context) == it } }
        column.addView(ui.label(getString(R.string.ha_every)))
        column.addView(ui.card(*minutes.mapIndexed { index, value ->
            ui.row(null, resources.getQuantityString(R.plurals.ha_minutes, value, value), null, choices[index]) {
                HomeAssistant.setMinutes(this, value)
                choices.forEachIndexed { at, choice -> choice.isChecked = at == index }
            }
        }.toTypedArray()))

        calls = Switch(this).apply { isChecked = HomeAssistant.reportsCalls(context) }
        calls.setOnCheckedChangeListener { _, on ->
            if (on == HomeAssistant.reportsCalls(this)) return@setOnCheckedChangeListener
            HomeAssistant.setReportsCalls(this, on)
            if (on && !granted(Manifest.permission.READ_CALL_LOG)) requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 4)
        }
        admin = Switch(this)
        admin.setOnCheckedChangeListener { _, on ->
            if (on == HaAdmin.active(this)) return@setOnCheckedChangeListener
            if (on) {
                startActivity(
                    Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, HaAdmin.component(this))
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.ha_admin_help)),
                )
            } else {
                HaAdmin.remove(this)
            }
        }
        column.addView(ui.label(getString(R.string.ha_more)))
        column.addView(ui.card(
            ui.switchRow(R.drawable.ic_call, getString(R.string.ha_calls), getString(R.string.ha_calls_help), calls),
            ui.switchRow(R.drawable.ic_home, getString(R.string.ha_admin), getString(R.string.ha_admin_help), admin),
        ))

        column.addView(ui.label(getString(R.string.ha_certificates)))
        val certificates = ui.card(
            ui.row(null, getString(R.string.ha_client_file), "", titleColor = ui.c.accent) { pick(PICK_CLIENT) }.also { clientSummary = ui.help(it) },
            ui.row(null, getString(R.string.ha_client_system), null, titleColor = ui.c.accent) {
                KeyChain.choosePrivateKeyAlias(this, { alias ->
                    if (alias != null) {
                        HaTls.chooseClient(this, alias)
                        runOnUiThread { certificatesChanged() }
                    }
                }, null, null, null, null)
            },
            ui.row(null, getString(R.string.ha_authority), "", titleColor = ui.c.accent) { pick(PICK_AUTHORITY) }.also { authoritySummary = ui.help(it) },
            ui.row(null, getString(R.string.ha_certificates_forget), null, titleColor = ui.c.warn) {
                HaTls.forget(this)
                certificatesChanged()
            },
        )
        column.addView(certificates)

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
                    if (on != HomeAssistant.allows(context, control)) {
                        HomeAssistant.setAllows(context, control, on)
                        showPermissions()
                    }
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
                setOnCheckedChangeListener { _, on ->
                    HomeAssistant.setSends(context, sensor, on)
                    if (on) askFor(sensor)
                }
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
        admin.isChecked = HaAdmin.active(this)
        showCertificates()
        showPermissions()
        HomeAssistant.update(this)
    }

    override fun onPause() {
        HomeAssistant.onStatusChange = null
        super.onPause()
    }

    private fun askFor(sensor: Sensor) {
        if (sensor == Sensor.WIFI && !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 1)
        }
        if (sensor == Sensor.CARRIER && !granted(Manifest.permission.READ_PHONE_STATE)) {
            requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 3)
        }
        showPermissions()
    }

    private fun showPermissions() {
        val locate = HomeAssistant.allows(this, Control.LOCATE)
        val location = (locate || HomeAssistant.sends(this, Sensor.WIFI)) && !granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val background = (locate || HomeAssistant.sends(this, Sensor.WIFI)) && !location && !backgroundLocation()
        val phone = HomeAssistant.sends(this, Sensor.CARRIER) && !granted(Manifest.permission.READ_PHONE_STATE)
        locationRow.visibility = if (location) View.VISIBLE else View.GONE
        backgroundRow.visibility = if (background) View.VISIBLE else View.GONE
        phoneRow.visibility = if (phone) View.VISIBLE else View.GONE
        permissionCard.visibility = if (location || background || phone) View.VISIBLE else View.GONE
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        showPermissions()
        HomeAssistant.refresh(this)
    }

    private fun pick(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(intent, request)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return
        if (requestCode == PICK_AUTHORITY) {
            imported(HaTls.importAuthority(this, bytes))
            return
        }
        val password = ui.field(R.id.ha_certificate_password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        AlertDialog.Builder(this)
            .setTitle(R.string.ha_certificate_password)
            .setView(password)
            .setPositiveButton(android.R.string.ok) { _, _ -> imported(HaTls.importClient(this, bytes, password.text.toString())) }
            .setNegativeButton(R.string.cancel_action, null)
            .show()
    }

    private fun imported(problem: String?) {
        if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show()
        certificatesChanged()
    }

    private fun certificatesChanged() {
        showCertificates()
        HomeAssistantLink.stop()
        HomeAssistant.refresh(this)
    }

    private fun showCertificates() {
        clientSummary.text = getString(if (HaTls.hasClient(this)) R.string.ha_certificate_set else R.string.ha_certificate_none)
        authoritySummary.text = getString(if (HaTls.hasAuthority(this)) R.string.ha_certificate_set else R.string.ha_certificate_none)
        clientSummary.visibility = View.VISIBLE
        authoritySummary.visibility = View.VISIBLE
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
                if (devices[at].calls) {
                    calls.isChecked = true
                    if (!granted(Manifest.permission.READ_CALL_LOG)) requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 4)
                }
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
        private const val PICK_CLIENT = 1
        private const val PICK_AUTHORITY = 2

        fun open(context: Context) = context.startActivity(Intent(context, HomeAssistantActivity::class.java))
    }
}
