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

/**
 * Names and photos from the phone's contacts, for the call log. Only used when the user has turned
 * on "Show contact names and photos" and granted the contacts permission. A photo goes to the PC once
 * per number as a 48 x 48 picture of raw RGBA pixels, like the app icons; [forget] sends them all again.
 */
object Contacts {
    private const val SIDE = 48
    private val sent = HashSet<String>()

    class Match(val name: String, val photo: Uri?)

    fun granted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** The contact with this phone number, or null when there is none or the lookup is not allowed. */
    fun lookup(context: Context, number: String): Match? {
        if (number.isEmpty() || !Share.get(context, Share.CONTACTS) || !granted(context)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (c.moveToFirst()) Match(c.getString(0) ?: "", c.getString(1)?.let(Uri::parse)) else null
            }
        } catch (e: Exception) {
            null // no permission after all, or a contacts app that cannot answer: the call log's own name is used
        }
    }

    /** `contact_photo` events for the numbers whose photo the PC has not been sent yet. */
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
            // The middle square of the picture, scaled down.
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
        null // a photo that cannot be read: the PC shows the contact's initial instead
    }
}
