package app.phonesync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import android.util.Base64
import org.json.JSONObject

object Contacts {
    private const val SIDE = 48
    private val sent = HashSet<String>()

    class Match(val name: String, val photo: Uri?)

    fun granted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun lookup(context: Context, number: String): Match? {
        if (number.isEmpty() || !Share.get(context, Share.CONTACTS) || !granted(context)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) Match(c.getString(0) ?: "", c.getString(1)?.let(Uri::parse)) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun photoEvents(context: Context, photos: Map<String, Uri>): List<JSONObject> {
        val fresh = synchronized(sent) { photos.filterKeys { sent.add(it) } }
        return fresh.mapNotNull { (number, uri) -> photoEvent(context, number, uri) }
    }

    fun forget() = synchronized(sent) { sent.clear() }

    private fun photoEvent(context: Context, number: String, uri: Uri): JSONObject? = try {
        val source = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        if (source == null) {
            null
        } else {
            val side = minOf(source.width, source.height)
            val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
            val bitmap = Bitmap.createScaledBitmap(square, SIDE, SIDE, true)
            val pixels = IntArray(SIDE * SIDE)
            bitmap.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
            JSONObject()
                .put("type", "contact_photo")
                .put("number", number)
                .put("size", SIDE)
                .put("rgba", Base64.encodeToString(Icons.toRgba(pixels), Base64.NO_WRAP))
        }
    } catch (e: Exception) {
        null
    }
}
