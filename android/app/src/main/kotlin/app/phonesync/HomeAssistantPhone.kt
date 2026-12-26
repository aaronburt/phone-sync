package app.phonesync

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.provider.CallLog
import android.telephony.TelephonyManager
import org.json.JSONObject

fun Context.granted(permission: String): Boolean = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun Context.backgroundLocation(): Boolean =
    Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

fun Context.locationOn(): Boolean {
    val manager = getSystemService(LocationManager::class.java)
    return Build.VERSION.SDK_INT < 28 || manager.isLocationEnabled
}

object HaPhoneState {
    @Suppress("DEPRECATION")
    fun wifi(context: Context, network: NetworkCapabilities?): String = when {
        network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true -> "disconnected"
        !context.granted(Manifest.permission.ACCESS_FINE_LOCATION) -> "permission_denied"
        !context.locationOn() -> "location_off"
        else -> {
            val name = context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.ssid?.removeSurrounding("\"")
            when {
                !name.isNullOrBlank() && name != "<unknown ssid>" -> name
                !context.backgroundLocation() -> "background_location_needed"
                else -> "not_available"
            }
        }
    }

    fun carrier(context: Context): String {
        if (!context.granted(Manifest.permission.READ_PHONE_STATE)) return "permission_denied"
        val name = context.getSystemService(TelephonyManager::class.java)?.networkOperatorName
        return if (name.isNullOrBlank()) "not_available" else name
    }
}

object HomeCalls {
    private fun <T> query(
        context: Context,
        columns: Array<String>,
        selection: String?,
        args: Array<String>?,
        order: String?,
        read: (android.database.Cursor) -> T,
    ): T? {
        if (!context.granted(Manifest.permission.READ_CALL_LOG)) return null
        return try {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, selection, args, order)?.use(read)
        } catch (e: SecurityException) {
            null
        }
    }

    fun latest(context: Context): Long? =
        query(context, arrayOf(CallLog.Calls._ID), null, null, "${CallLog.Calls._ID} DESC") { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun after(context: Context, id: Long): List<Pair<Long, String>> {
        val columns = arrayOf(
            CallLog.Calls._ID, CallLog.Calls.TYPE, CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME, CallLog.Calls.DURATION, CallLog.Calls.DATE,
        )
        return query(context, columns, "${CallLog.Calls._ID} > ?", arrayOf(id.toString()), "${CallLog.Calls._ID} ASC") {
            val calls = mutableListOf<Pair<Long, String>>()
            while (it.moveToNext() && calls.size < 20) {
                val json = JSONObject()
                    .put("id", it.getLong(0))
                    .put("type", callType(it.getInt(1)))
                    .put("number", it.getString(2) ?: "")
                    .put("name", it.getString(3) ?: "")
                    .put("duration", it.getLong(4))
                    .put("timestamp", it.getLong(5))
                calls.add(it.getLong(0) to json.toString())
            }
            calls
        }.orEmpty()
    }

    fun summary(context: Context): Map<String, String> {
        val missed = query(
            context, arrayOf(CallLog.Calls._ID), "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.IS_READ} = 0",
            arrayOf(CallLog.Calls.MISSED_TYPE.toString()), null,
        ) { it.count } ?: return emptyMap()
        val last = query(context, arrayOf(CallLog.Calls.TYPE), null, null, "${CallLog.Calls.DATE} DESC") {
            if (it.moveToFirst()) callType(it.getInt(0)) else "none"
        } ?: return emptyMap()
        return mapOf(Extra.MISSED_CALLS.key to missed.toString(), Extra.LAST_CALL.key to last)
    }
}

object HaAdmin {
    fun component(context: Context) = ComponentName(context, HaAdminReceiver::class.java)

    private fun policy(context: Context) = context.getSystemService(DevicePolicyManager::class.java)

    fun active(context: Context): Boolean = policy(context).isAdminActive(component(context))

    fun remove(context: Context) = policy(context).removeActiveAdmin(component(context))

    fun lock(context: Context): String {
        if (!active(context)) return "not_admin"
        return try {
            policy(context).lockNow()
            "locked"
        } catch (e: SecurityException) {
            "not_admin"
        }
    }

    fun failedAttempts(context: Context): Int = try {
        policy(context).currentFailedPasswordAttempts
    } catch (e: SecurityException) {
        0
    }
}

class HaAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        context.getString(R.string.ha_admin_disable)

    @Deprecated("Replaced on Android 8 by the variant that also names the user")
    override fun onPasswordFailed(context: Context, intent: Intent) {
        HomeAssistant.unlockFailed(context, HaAdmin.failedAttempts(context))
    }
}

object HaAlarm {
    private fun intent(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, HaAlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(context: Context, minutes: Int) {
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + minutes * 60_000L, intent(context),
        )
    }

    fun cancel(context: Context) = context.getSystemService(AlarmManager::class.java).cancel(intent(context))
}

class HaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        KeepAlive.start(context)
        HomeAssistant.update(context)
    }
}
