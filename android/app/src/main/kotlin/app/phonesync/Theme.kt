package app.phonesync

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.WindowInsets

/** The colours of the app's screens, light or dark like the phone's setting. */
internal class Colors(dark: Boolean) {
    val bg = if (dark) 0xFF1B1D21.toInt() else 0xFFF7F8FA.toInt()
    val card = if (dark) 0xFF2A2E34.toInt() else 0xFFFFFFFF.toInt()
    val border = if (dark) 0xFF33383F.toInt() else 0xFFE3E7EB.toInt()
    val text = if (dark) 0xFFE8EAED.toInt() else 0xFF1B1F24.toInt()
    val muted = if (dark) 0xFF98A0AA.toInt() else 0xFF59636E.toInt()
    val accent = if (dark) 0xFF4C9AE6.toInt() else 0xFF0F6CBD.toInt()
    val accentText = if (dark) 0xFF0B1520.toInt() else 0xFFFFFFFF.toInt()
    val good = if (dark) 0xFF4CC26B.toInt() else 0xFF1A7F37.toInt()
    val off = if (dark) 0xFF3F454D.toInt() else 0xFFC4CBD3.toInt()
    val accentSoft = if (dark) 0xFF21364B.toInt() else 0xFFE3EEF9.toInt()
    val warn = if (dark) 0xFFE3B341.toInt() else 0xFF9A6700.toInt()
    val warnSoft = if (dark) 0xFF3A3220.toInt() else 0xFFFFF5D6.toInt()
    val bad = if (dark) 0xFFF47067.toInt() else 0xFFCF222E.toInt()
}

internal fun Context.colors() = Colors(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)

/** Left, top, right and bottom: the room taken by the status bar, the navigation bar and a display cutout. */
internal fun systemBarInsets(insets: WindowInsets): IntArray =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        intArrayOf(bars.left, bars.top, bars.right, bars.bottom)
    } else {
        @Suppress("DEPRECATION")
        intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
    }
