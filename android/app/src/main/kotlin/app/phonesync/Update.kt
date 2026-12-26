package app.phonesync

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Update {
    private const val RELEASES_URL = "https://api.github.com/repos/aaronburt/phone-sync/releases?per_page=50"
    private const val TAG_PREFIX = "android-v"

    private const val DOWNLOAD_PREFIX = "https://github.com/aaronburt/phone-sync/releases/download/"

    class Newer(val version: String, val url: String, val apk: String?)

    fun trustedDownload(url: String): Boolean = url.startsWith(DOWNLOAD_PREFIX)

    fun parseVersion(text: String): Long? {
        val parts = text.split(".")
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return major * 1_000_000L + minor
    }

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
                best = Newer(version, release.optString("html_url"), apkUrl(release, version))
            }
        }
        if (best == null) throw IOException("no Android release found on GitHub")
        return if (bestKey > current) best else null
    }

    fun apkName(version: String): String = "phonesync-android-v$version.apk"

    private fun apkUrl(release: org.json.JSONObject, version: String): String? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val url = asset.optString("browser_download_url")
            if (asset.optString("name") == apkName(version) && trustedDownload(url)) return url
        }
        return null
    }

    fun install(context: Context, apkUrl: String) {
        if (!trustedDownload(apkUrl)) throw IOException("the download address is not on GitHub")
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val connection = URL(apkUrl).openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.setRequestProperty("User-Agent", "phonesync")
                    if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
                    session.openWrite("phonesync.apk", 0, -1).use { out ->
                        connection.inputStream.use { it.copyTo(out) }
                        session.fsync(out)
                    }
                } finally {
                    connection.disconnect()
                }
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(context, UpdateReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            installer.abandonSession(id)
            throw e
        }
    }
}
