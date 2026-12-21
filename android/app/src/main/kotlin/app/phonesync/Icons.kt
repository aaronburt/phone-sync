package app.phonesync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import org.json.JSONObject

object Icons {
    private const val SIDE = 64
    private val sent = HashSet<String>()

    fun eventsFor(context: Context, packages: Collection<String>): List<JSONObject> {
        val fresh = synchronized(sent) { packages.filter { sent.add(it) } }
        return fresh.mapNotNull { iconEvent(context, it) }
    }

    fun forget() = synchronized(sent) { sent.clear() }

    private fun iconEvent(context: Context, packageName: String): JSONObject? = try {
        val drawable = context.packageManager.getApplicationIcon(packageName)
        val bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, SIDE, SIDE)
        drawable.draw(Canvas(bitmap))
        val pixels = IntArray(SIDE * SIDE)
        bitmap.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        JSONObject()
            .put("type", "app_icon")
            .put("package", packageName)
            .put("size", SIDE)
            .put("rgba", Base64.encodeToString(toRgba(pixels), Base64.NO_WRAP))
    } catch (e: Exception) {
        null
    }

    fun toRgba(argb: IntArray): ByteArray {
        val out = ByteArray(argb.size * 4)
        for ((i, c) in argb.withIndex()) {
            out[i * 4] = (c shr 16).toByte()
            out[i * 4 + 1] = (c shr 8).toByte()
            out[i * 4 + 2] = c.toByte()
            out[i * 4 + 3] = (c shr 24).toByte()
        }
        return out
    }
}
