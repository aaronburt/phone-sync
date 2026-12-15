package app.phonesync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** "PhoneSync" in the Share menu: sends the shared text to the PC's clipboard. It has no screen. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        when {
            text.isNullOrEmpty() -> Unit
            Share.paused(this) -> Toast.makeText(this, R.string.clipboard_paused, Toast.LENGTH_LONG).show()
            !Share.get(this, Share.CLIPBOARD) -> Toast.makeText(this, R.string.clipboard_off, Toast.LENGTH_LONG).show()
            else -> {
                Clipboard.send(this, text)
                Toast.makeText(this, R.string.clipboard_sent, Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}
