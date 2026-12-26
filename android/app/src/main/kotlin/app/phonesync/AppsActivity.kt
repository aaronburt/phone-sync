package app.phonesync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView

class AppsActivity : Activity() {
    private class AppRow(val packageName: String, val label: String)

    private lateinit var c: Colors
    private var all: List<AppRow> = emptyList()
    private var shown: List<AppRow> = emptyList()
    private var changed = false
    private var home = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        c = colors()
        home = intent.getBooleanExtra(HOME, false)
        all = launchableApps()
        shown = all

        val search = EditText(this).apply {
            setHint(R.string.apps_search_hint)
            setSingleLine()
            setTextColor(c.text)
            setHintTextColor(c.muted)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString()?.trim().orEmpty()
                    shown = all.filter { it.label.contains(query, ignoreCase = true) }
                    adapter.notifyDataSetChanged()
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            })
        }
        val list = ListView(this).apply {
            divider = null
            adapter = this@AppsActivity.adapter
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(c.bg)
            addView(Ui(this@AppsActivity).heading(getString(R.string.apps_title), back = true))
            addView(title(getString(if (home) R.string.ha_apps_help else R.string.apps_help), 13f, muted = true))
            addView(search)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setOnApplyWindowInsetsListener { view, insets ->
                val (left, top, right, bottom) = systemBarInsets(insets)
                view.setPadding(dp(16) + left, dp(8) + top, dp(16) + right, dp(8) + bottom)
                insets
            }
        }
        setContentView(column)
    }

    override fun onPause() {
        if (changed) {
            changed = false
            SyncService.instance?.resync()
        }
        super.onPause()
    }

    @Suppress("DEPRECATION")
    private fun launchableApps(): List<AppRow> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .map { AppRow(it.activityInfo.packageName, it.loadLabel(packageManager).toString()) }
            .filter { it.packageName != packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = shown[position]
            val toggle = Switch(this@AppsActivity)
            val line = LinearLayout(this@AppsActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                addView(title(row.label, 15f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(toggle)
            }
            toggle.isChecked = if (home) {
                row.packageName in HomeAssistant.apps(this@AppsActivity)
            } else {
                Apps.allowed(this@AppsActivity, row.packageName)
            }
            toggle.setOnCheckedChangeListener { _, on ->
                if (home) {
                    HomeAssistant.setApp(this@AppsActivity, row.packageName, on)
                } else {
                    Apps.setAllowed(this@AppsActivity, row.packageName, on)
                    changed = true
                }
            }
            return line
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun title(content: String, size: Float, bold: Boolean = false, muted: Boolean = false) = TextView(this).apply {
        text = content
        textSize = size
        setTextColor(if (muted) c.muted else c.text)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    companion object {
        private const val HOME = "home_assistant"

        fun open(context: Context, homeAssistant: Boolean = false) =
            context.startActivity(Intent(context, AppsActivity::class.java).putExtra(HOME, homeAssistant))
    }
}
