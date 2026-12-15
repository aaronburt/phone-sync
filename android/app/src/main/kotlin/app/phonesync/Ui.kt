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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** The pieces the screens are built from: headings, cards of rows, and the rows themselves. */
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

    /** A screen: a scrolling column on the background colour, padded clear of the system bars. */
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

    /** The screen's title, with a back arrow on screens other than the main one. */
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

    /** A small label above a card, like a settings group. */
    fun label(content: String) = text(content, 13f, muted = true, medium = true).apply {
        setPadding(dp(4), dp(22), dp(4), dp(8))
    }

    /** A rounded card holding rows, with a line between each two rows that are showing. */
    fun card(vararg rows: View, fill: Int = c.card, border: Boolean = true) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(fill)
            if (border) setStroke(dp(1), c.border)
            cornerRadius = dp(18).toFloat()
        }
        clipToOutline = true // keeps the touch ripple inside the rounded corners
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

    /**
     * An icon, a title with a line of help under it, and something at the end (a switch, an arrow, a button).
     * The help line is kept as the row's tag, for [help].
     */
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

    /** The help line of a row, to change it later. */
    fun help(row: View) = row.tag as TextView

    /** A row whose switch can also be flipped by tapping anywhere on the row. */
    fun switchRow(iconRes: Int?, title: String, help: String, toggle: Switch) =
        row(iconRes, title, help, toggle) { toggle.toggle() }

    fun chevron() = icon(R.drawable.ic_chevron, c.muted).apply { layoutParams = ViewGroup.LayoutParams(dp(20), dp(20)) }

    /** A small rounded button in the accent colour, for the end of a row. */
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

    fun gap(height: Int) = View(activity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

    private fun ripple(borderless: Boolean = false) = TypedValue().let {
        val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        activity.theme.resolveAttribute(attr, it, true)
        activity.getDrawable(it.resourceId)
    }
}
