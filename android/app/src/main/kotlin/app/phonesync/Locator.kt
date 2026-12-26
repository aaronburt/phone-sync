package app.phonesync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONObject

object Locator {
    private const val WAIT_MS = 25_000L
    private const val AWAKE_MS = 40_000L
    private const val GOOD_METRES = 30f
    private const val RECENT_MS = 30_000L

    private val handler = Handler(Looper.getMainLooper())
    private val waiting = mutableListOf<Long>()

    fun foregroundGranted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun granted(context: Context): Boolean = foregroundGranted(context) && (
        Build.VERSION.SDK_INT < 29 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        )

    fun find(context: Context, id: Long) {
        val app = context.applicationContext
        val problem = when {
            !Share.get(app, Share.LOCATION) -> "Find my phone is off on the phone"
            !granted(app) -> "the phone app isn't allowed to use location all the time"
            else -> null
        }
        if (problem != null) {
            answer(app, listOf(id), null, problem)
            return
        }
        waiting.add(id)
        if (waiting.size == 1) search(app)
    }

    @SuppressLint("MissingPermission")
    private fun search(context: Context) {
        val manager = context.getSystemService(LocationManager::class.java)
        val available = manager.allProviders
        val wanted = if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in available) {
            listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER)
        } else {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        }
        val providers = wanted.filter { it in available && manager.isProviderEnabled(it) }
        if (providers.isEmpty()) {
            finish(context, null, "location is turned off on the phone")
            return
        }
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:locate").acquire(AWAKE_MS)

        var best: Location? = null
        var listener: LocationListener? = null
        val stop = Runnable {
            listener?.let { manager.removeUpdates(it) }
            listener = null
            val found = best ?: providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time }
            finish(context, found, if (found == null) "the phone couldn't work out where it is" else null)
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val current = best
                if (current == null || location.accuracy <= current.accuracy) best = location
                if (location.accuracy <= GOOD_METRES && System.currentTimeMillis() - location.time < RECENT_MS) {
                    handler.removeCallbacks(stop)
                    stop.run()
                }
            }

            override fun onProviderEnabled(provider: String) = Unit

            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Called before Android 10")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        handler.postDelayed(stop, WAIT_MS)
        for (provider in providers) {
            listener?.let { manager.requestLocationUpdates(provider, 0L, 0f, it, Looper.getMainLooper()) }
        }
    }

    private fun finish(context: Context, location: Location?, problem: String?) {
        val ids = waiting.toList()
        waiting.clear()
        if (!Share.get(context, Share.LOCATION)) {
            answer(context, ids, null, "Find my phone is off on the phone")
        } else {
            answer(context, ids, location, problem)
        }
    }

    private fun answer(context: Context, ids: List<Long>, location: Location?, problem: String?) {
        val events = mutableListOf<JSONObject>()
        if (location != null) {
            events.add(
                JSONObject()
                    .put("type", "location")
                    .put("lat", location.latitude)
                    .put("lon", location.longitude)
                    .put("accuracy", location.accuracy.toDouble())
                    .put("time", location.time),
            )
        }
        ids.forEach {
            events.add(JSONObject().put("type", "command_result").put("id", it).put("ok", problem == null).put("error", problem ?: ""))
        }
        if (problem != null) SyncLog.add("location not sent: $problem")
        Sender.send(context, *events.toTypedArray())
    }
}
