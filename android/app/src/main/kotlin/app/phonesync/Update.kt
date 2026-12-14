package app.phonesync

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Update check: asks GitHub for the newest "android-vX.Y" release and says whether it is newer
 * than this build. Nothing is installed; the caller opens the release page in the browser.
 */
object Update {
    private const val RELEASES_URL = "https://api.github.com/repos/aaronburt/phone-sync/releases?per_page=50"
    private const val TAG_PREFIX = "android-v"

    class Newer(val version: String, val url: String)

    /** "1.2" -> a number that sorts like Major.Minor, or null when it isn't one (local builds say "0.0-dev"). */
    fun parseVersion(text: String): Long? {
        val parts = text.split(".")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return major * 1_000_000L + minor
    }

    /** Null when this build is up to date. Blocks, so call it off the main thread. Throws when GitHub can't be read. */
    fun check(currentVersionName: String): Newer? {
        val connection = URL(RELEASES_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "phonesync")
            if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return newest(body, parseVersion(currentVersionName) ?: 0)
        } finally {
            connection.disconnect()
        }
    }

    /** Picks the highest "android-vX.Y" release (drafts ignored) from GitHub's release list. */
    private fun newest(releasesJson: String, current: Long): Newer? {
        val list = JSONArray(releasesJson)
        var best: Newer? = null
        var bestKey = -1L
        for (i in 0 until list.length()) {
            val release = list.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val tag = release.optString("tag_name")
            if (!tag.startsWith(TAG_PREFIX)) continue
            val version = tag.removePrefix(TAG_PREFIX)
            val key = parseVersion(version) ?: continue
            if (key > bestKey) {
                bestKey = key
                best = Newer(version, release.optString("html_url"))
            }
        }
        if (best == null) throw IOException("no Android release found on GitHub")
        return if (bestKey > current) best else null
    }
}
