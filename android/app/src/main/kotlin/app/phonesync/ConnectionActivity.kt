package app.phonesync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class ConnectionActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var relayAddress: EditText
    private lateinit var relayUser: EditText
    private lateinit var relayPassword: EditText
    private lateinit var relayPrefix: EditText
    private lateinit var relaySource: TextView
    private lateinit var usePcButton: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val column = LinearLayout(this)
        column.addView(ui.heading(getString(R.string.connection_title), back = true))

        host = ui.field(R.id.connection_host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        port = ui.field(R.id.connection_port, InputType.TYPE_CLASS_NUMBER)
        column.addView(ui.label(getString(R.string.connection_local)))
        column.addView(ui.card(
            ui.formRow(getString(R.string.connection_host), host),
            ui.formRow(getString(R.string.connection_port), port),
            ui.actionRow(getString(R.string.connection_local_help), ui.pill(getString(R.string.save_action)) { saveLocal() }),
        ))

        relayAddress = ui.field(R.id.connection_relay_address, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        relayUser = ui.field(R.id.connection_relay_user, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        relayPassword = ui.field(R.id.connection_relay_password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        relayPrefix = ui.field(R.id.connection_relay_prefix, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        relayAddress.setHint(R.string.connection_relay_address_hint)
        relayPrefix.hint = DEFAULT_PREFIX
        relaySource = ui.text("", 13f, muted = true).apply { setPadding(ui.dp(4), ui.dp(10), ui.dp(4), ui.dp(10)) }
        usePcButton = ui.pill(getString(R.string.connection_use_pc)) {
            Relay.usePc(this)
            apply()
            fillRelay()
        }
        column.addView(ui.label(getString(R.string.connection_relay)))
        column.addView(ui.card(
            ui.formRow(getString(R.string.connection_relay_address), relayAddress),
            ui.formRow(getString(R.string.connection_user), relayUser),
            ui.formRow(getString(R.string.connection_password), relayPassword),
            ui.formRow(getString(R.string.connection_prefix), relayPrefix),
            ui.actionRow(getString(R.string.connection_relay_help), ui.pill(getString(R.string.save_action)) { saveRelay() }),
        ))
        column.addView(relaySource)
        column.addView(usePcButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        setContentView(ui.screen(column))
        if (savedInstanceState == null) {
            fillLocal()
            fillRelay()
        } else {
            showRelaySource()
        }
    }

    private fun fillLocal() {
        val pc = PcStore.get(this) ?: return
        host.setText(pc.host)
        port.setText(getString(R.string.number, pc.port))
    }

    private fun fillRelay() {
        val relay = Relay.config(this)
        relayAddress.setText(relay?.let { getString(R.string.connection_relay_url, it.host, it.port) } ?: "")
        relayUser.setText(relay?.user ?: "")
        relayPassword.setText(relay?.password ?: "")
        relayPrefix.setText(relay?.prefix ?: "")
        showRelaySource()
    }

    private fun showRelaySource() {
        val own = Relay.isOwn(this)
        relaySource.setText(if (own) R.string.connection_from_phone else R.string.connection_from_pc)
        usePcButton.visibility = if (own) View.VISIBLE else View.GONE
    }

    private fun saveLocal() {
        val newHost = parseHost(host.text.toString())
        val newPort = parsePort(port.text.toString())
        host.error = if (newHost == null) getString(R.string.connection_bad_host) else null
        port.error = if (newPort == null) getString(R.string.connection_bad_port) else null
        if (newHost == null || newPort == null) return
        PcStore.move(this, newHost, newPort)
        SyncLog.add("PC address set to $newHost:$newPort")
        apply()
        fillLocal()
        saved()
    }

    private fun saveRelay() {
        val address = relayAddress.text.toString().trim()
        val parsed = parseRelayAddress(address)
        val prefix = parseRelayPrefix(relayPrefix.text.toString())
        val badAddress = address.isNotEmpty() && parsed == null
        relayAddress.error = if (badAddress) getString(R.string.connection_bad_relay) else null
        relayPrefix.error = if (prefix == null) getString(R.string.connection_bad_prefix) else null
        if (badAddress || prefix == null) return
        val config = parsed?.let { (relayHost, relayPort) ->
            RelayConfig(relayHost, relayPort, relayUser.text.toString().trim(), relayPassword.text.toString(), prefix)
        }
        Relay.saveOwn(this, config)
        apply()
        fillRelay()
        saved()
    }

    private fun apply() {
        Relay.stop()
        Sender.retryDirect()
        KeepAlive.applyMode(this)
    }

    private fun saved() = Toast.makeText(this, R.string.connection_saved, Toast.LENGTH_SHORT).show()

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, ConnectionActivity::class.java))
    }
}
