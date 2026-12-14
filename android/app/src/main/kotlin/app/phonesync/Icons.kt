package app.phonesync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import org.json.JSONObject

/**
 * App icons for the PC. Each one goes once per app, as a 64 x 64 picture of raw RGBA pixels
 * (straight alpha, base64), so the PC needs no image decoder. After a failed send the PC may have
 * lost them (it was closed), so [forget] makes every icon go again with the next notifications.
 */
object Icons {
    private const val SIDE = 64
    private val sent = HashSet<String>()

    /** `app_icon` events for the packages whose icon the PC has not been sent yet. */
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
        null // an app that has gone, or an icon that cannot be drawn: the PC shows a letter instead
    }

    /** Android's ARGB colour ints as bytes in the order R, G, B, A. */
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
