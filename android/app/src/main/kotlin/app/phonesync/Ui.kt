package app.phonesync

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

internal class Ui(private val activity: Activity) {
    val c = activity.colors()
    private val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    fun text(content: CharSequence, size: Float, muted: Boolean = false, medium: Boolean = false) = TextView(activity).apply {
        text = content
        textSize = size
        setTextColor(if (muted) c.muted else c.text)
        if (medium) typeface = this@Ui.medium
    }

    fun screen(column: LinearLayout): ScrollView {
        column.orientation = LinearLayout.VERTICAL
        val scroll = ScrollView(activity).apply {
            setBackgroundColor(c.bg)
            addView(column)
        }
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val (left, top, right, bottom) = systemBarInsets(insets)
            column.setPadding(dp(16) + left, dp(8) + top, dp(16) + right, dp(24) + bottom)
            insets
        }
        return scroll
    }

    fun heading(title: String, back: Boolean = false) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(14), dp(4), dp(16))
        if (back) {
            addView(icon(R.drawable.ic_back, c.text).apply {
                contentDescription = activity.getString(R.string.back_action)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = ripple(borderless = true)
                setOnClickListener { activity.finish() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = -dp(10); marginEnd = dp(6) })
        }
        addView(text(title, if (back) 22f else 26f).apply { setTypeface(typeface, Typeface.BOLD) })
    }

    fun label(content: String) = text(content, 13f, muted = true, medium = true).apply {
        setPadding(dp(4), dp(22), dp(4), dp(8))
    }

    fun card(vararg rows: View, fill: Int = c.card, border: Boolean = true) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(fill)
            if (border) setStroke(dp(1), c.border)
            cornerRadius = dp(18).toFloat()
        }
        clipToOutline = true
        dividerDrawable = GradientDrawable().apply {
            setColor(c.border)
            setSize(0, dp(1))
        }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        rows.forEach { addView(it) }
    }

    fun icon(res: Int, tint: Int) = ImageView(activity).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
    }

    fun row(iconRes: Int?, title: String, help: String?, end: View? = null, iconTint: Int = c.muted, titleColor: Int = c.text, onClick: (() -> Unit)? = null) =
        LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            if (iconRes != null) {
                addView(icon(iconRes, iconTint), LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(16) })
            }
            val helpView = text(help ?: "", 13f, muted = true).apply {
                visibility = if (help == null) View.GONE else View.VISIBLE
                setPadding(0, dp(2), 0, 0)
            }
            tag = helpView
            val words = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 16f, medium = true).apply { setTextColor(titleColor) })
                addView(helpView)
            }
            addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (end != null) addView(end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
            if (onClick != null) {
                background = ripple()
                setOnClickListener { onClick() }
            }
        }

    fun help(row: View) = row.tag as TextView

    fun switchRow(iconRes: Int?, title: String, help: String, toggle: Switch) =
        row(iconRes, title, help, toggle) { toggle.toggle() }

    fun chevron() = icon(R.drawable.ic_chevron, c.muted).apply { layoutParams = ViewGroup.LayoutParams(dp(20), dp(20)) }

    fun pill(label: String, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        typeface = medium
        setTextColor(c.accent)
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(40)
        minimumHeight = dp(40)
        stateListAnimator = null
        setPadding(dp(16), 0, dp(16), 0)
        background = GradientDrawable().apply {
            setColor(c.accentSoft)
            cornerRadius = dp(20).toFloat()
        }
        setOnClickListener { onClick() }
    }

    fun field(viewId: Int, type: Int) = EditText(activity).apply {
        id = viewId
        inputType = type
        textSize = 16f
        setTextColor(c.text)
        setHintTextColor(c.muted)
        backgroundTintList = ColorStateList.valueOf(c.accent)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }

    fun formRow(label: String, field: EditText) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(4))
        addView(text(label, 13f, muted = true, medium = true).apply { labelFor = field.id })
        addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun actionRow(help: String, button: View) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        addView(text(help, 13f, muted = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
    }

    fun gap(height: Int) = View(activity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

    private fun ripple(borderless: Boolean = false) = TypedValue().let {
        val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        activity.theme.resolveAttribute(attr, it, true)
        activity.getDrawable(it.resourceId)
    }
}
