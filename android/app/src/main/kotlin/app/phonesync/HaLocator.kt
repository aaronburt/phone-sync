package app.phonesync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import org.json.JSONObject

object HaLocator {
    private const val WAIT_MS = 30_000L
    private const val GOOD_METRES = 30f
    private const val RECENT_MS = 30 * 60 * 1000L

    private val handler = Handler(Looper.getMainLooper())
    private var searching = false

    @SuppressLint("MissingPermission")
    fun find(context: Context) {
        if (searching) return
        val app = context.applicationContext
        val manager = app.getSystemService(LocationManager::class.java)
        val providers = listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { it in manager.allProviders && manager.isProviderEnabled(it) }
        val problem = when {
            !app.granted(Manifest.permission.ACCESS_FINE_LOCATION) -> "permission_denied"
            !app.backgroundLocation() -> "background_location_needed"
            !app.locationOn() || providers.isEmpty() -> "location_off"
            else -> null
        }
        if (problem != null) {
            HomeAssistant.located(app, null, problem)
            return
        }
        searching = true
        app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:ha-locate").acquire(WAIT_MS + 5_000)
        var best: Location? = null
        var listener: LocationListener? = null
        val stop = Runnable {
            listener?.let { manager.removeUpdates(it) }
            listener = null
            searching = false
            val found = best ?: providers.mapNotNull { manager.getLastKnownLocation(it) }
                .filter { System.currentTimeMillis() - it.time < RECENT_MS }
                .maxByOrNull { it.time }
            HomeAssistant.located(app, found?.let { json(it) }, if (found == null) "timed_out" else "ok")
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val current = best
                if (current == null || location.accuracy <= current.accuracy) best = location
                if (location.accuracy <= GOOD_METRES) {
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

    private fun json(location: Location): String {
        val json = JSONObject().put("latitude", location.latitude).put("longitude", location.longitude)
            .put("fix_time", location.time).put("provider", location.provider)
        if (location.hasAccuracy()) json.put("gps_accuracy", location.accuracy.toDouble())
        if (location.hasAltitude()) json.put("altitude", location.altitude)
        if (location.hasSpeed()) json.put("speed", location.speed.toDouble())
        if (location.hasBearing()) json.put("bearing", location.bearing.toDouble())
        return json.toString()
    }
}
