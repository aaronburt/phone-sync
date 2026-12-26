package app.phonesync

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.text.DateFormat
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.roundToInt

data class HaServer(val host: String, val port: Int, val user: String, val password: String)

class HaMessage(val topic: String, val payload: String, val lifeSeconds: Int = 0, val retain: Boolean = true)

object HomeAssistant {
    private const val AWAKE_MS = 30_000L
    private const val STATE_LIFE_S = 60 * 60
    private const val CONFIG_LIFE_S = 7 * 24 * 60 * 60
    private const val COLLECT_MS = 3_000

    private const val EVENT_LIFE_S = 300
    private const val MAX_WAITING = 50

    private var lastBoot: Instant? = null
    private val waiting = ArrayDeque<Pair<Long, String>>()

    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean(false)

    private var sentValues: String? = null
    private var sentAt: Long? = null
    private var triedAt: Long? = null

    @Volatile
    private var error: String? = null

    @Volatile
    private var lastSent: Long? = null

    @Volatile
    var onStatusChange: (() -> Unit)? = null

    private fun prefs(context: Context) = context.getSharedPreferences("phonesync", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("ha_on", false)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("ha_on", on).apply()
        SyncLog.add(if (on) "Home Assistant turned on" else "Home Assistant turned off")
        HomeAssistantLink.stop()
        if (on) KeepAlive.start(context)
        changed(context)
    }

    fun server(context: Context): HaServer? {
        val saved = prefs(context)
        val host = saved.getString("ha_host", null) ?: return null
        return HaServer(host, saved.getInt("ha_port", 8883), saved.getString("ha_user", "") ?: "", saved.getString("ha_password", "") ?: "")
    }

    fun name(context: Context): String = prefs(context).getString("ha_name", null) ?: Build.MODEL

    fun save(context: Context, server: HaServer, name: String) {
        prefs(context).edit()
            .putString("ha_host", server.host).putInt("ha_port", server.port)
            .putString("ha_user", server.user).putString("ha_password", server.password)
            .putString("ha_name", name.ifBlank { Build.MODEL })
            .apply()
        HomeAssistantLink.stop()
        changed(context)
    }

    fun sends(context: Context, sensor: Sensor): Boolean = prefs(context).getBoolean("ha_send_${sensor.key}", true)

    fun setSends(context: Context, sensor: Sensor, on: Boolean) {
        prefs(context).edit().putBoolean("ha_send_${sensor.key}", on).apply()
        changed(context)
    }

    fun forwards(context: Context): Boolean = prefs(context).getBoolean("ha_notify", false)

    fun setForwards(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("ha_notify", on).apply()
    }

    fun apps(context: Context): Set<String> = prefs(context).getStringSet("ha_apps", null)?.toSet() ?: emptySet()

    fun setApp(context: Context, packageName: String, on: Boolean) {
        val apps = if (on) apps(context) + packageName else apps(context) - packageName
        prefs(context).edit().putStringSet("ha_apps", apps).apply()
    }

    fun notify(context: Context, event: String) {
        val app = context.applicationContext
        awake(app) {
            waiting.addLast(SystemClock.elapsedRealtime() to event)
            while (waiting.size > MAX_WAITING) waiting.removeFirst()
            sendEvents(app)
        }
    }

    private fun sendEvents(context: Context) {
        val now = SystemClock.elapsedRealtime()
        waiting.removeAll { now - it.first > EVENT_LIFE_S * 1000L }
        if (waiting.isEmpty() || !enabled(context) || !forwards(context) || Share.paused(context)) return
        val server = server(context) ?: return
        val topic = HaTopics(id(context)).notifications
        val messages = waiting.map { HaMessage(topic, it.second, EVENT_LIFE_S, retain = false) }
        if (attempt { publish(server, client(context), messages) }) {
            waiting.clear()
            lastSent = System.currentTimeMillis()
        }
        onStatusChange?.invoke()
    }

    fun allows(context: Context, control: Control): Boolean = prefs(context).getBoolean("ha_control_${control.key}", false)

    fun setAllows(context: Context, control: Control, on: Boolean) {
        prefs(context).edit().putBoolean("ha_control_${control.key}", on).apply()
        if (on) KeepAlive.start(context)
        HomeAssistantLink.stop()
        changed(context)
    }

    fun wantsLink(context: Context): Boolean =
        enabled(context) && !Share.paused(context) && server(context) != null && Control.entries.any { allows(context, it) }

    fun refresh(context: Context) {
        if (enabled(context)) changed(context)
    }

    fun summary(context: Context): String {
        val failed = error
        val sent = lastSent
        return when {
            failed != null -> context.getString(R.string.ha_error, failed)
            !enabled(context) -> context.getString(R.string.ha_off)
            sent != null -> context.getString(R.string.ha_connected, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(sent)))
            else -> context.getString(R.string.ha_waiting)
        }
    }

    private fun changed(context: Context) {
        val app = context.applicationContext
        worker.execute {
            sentAt = null
            triedAt = null
            error = null
            onStatusChange?.invoke()
        }
        update(app)
    }

    fun update(context: Context) {
        val app = context.applicationContext
        HomeAssistantLink.ensure(app)
        if (!enabled(app) && !prefs(app).getBoolean("ha_online", false)) return
        if (Share.paused(app) || !queued.compareAndSet(false, true)) return
        awake(app) {
            queued.set(false)
            sendEvents(app)
            run(app)
        }
    }

    private fun awake(context: Context, job: () -> Unit) {
        val lock = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:ha")
        lock.acquire(AWAKE_MS)
        worker.execute {
            try {
                job()
            } finally {
                if (lock.isHeld) lock.release()
            }
        }
    }

    fun remove(context: Context) {
        val app = context.applicationContext
        setEnabled(app, false)
        awake(app) {
            val server = server(app) ?: return@awake
            val topics = HaTopics(id(app))
            val empty = listOf(topics.config, topics.availability, topics.state(REFRESH_RESULT)) +
                Sensor.entries.map { topics.state(it) } + Control.entries.map { topics.state(it.key) }
            attempt { publish(server, client(app), empty.map { HaMessage(it, "") }) }
            onStatusChange?.invoke()
        }
    }

    fun findSatellites(context: Context, found: (Result<List<HaDevice>>) -> Unit) {
        val app = context.applicationContext
        awake(app) {
            found(runCatching {
                val server = server(app) ?: throw IOException("no server saved")
                retained(server, client(app), "homeassistant/device/+/config")
                    .mapNotNull { satelliteDevice(it) }
                    .distinctBy { it.id }
            })
        }
    }

    fun takeOver(context: Context, device: HaDevice) {
        val edit = prefs(context).edit().putString("ha_id", device.id).putString("ha_name", device.name)
        device.controls.forEach { edit.putBoolean("ha_control_${it.key}", true) }
        edit.apply()
        HomeAssistantLink.stop()
        if (device.controls.isNotEmpty()) KeepAlive.start(context)
        SyncLog.add("Home Assistant: took over ${device.name}")
        changed(context)
    }

    private fun attempt(job: () -> Unit): Boolean = try {
        job()
        error = null
        true
    } catch (e: Exception) {
        val reason = e.message ?: e.javaClass.simpleName
        if (reason != error) SyncLog.add("Home Assistant: $reason")
        error = reason
        false
    }

    private fun client(context: Context) = "phonesync-ha-${id(context)}"

    private fun run(context: Context) {
        if (Share.paused(context)) return
        val server = server(context) ?: return
        val on = enabled(context)
        val topics = HaTopics(id(context))
        if (!on) {
            if (!prefs(context).getBoolean("ha_online", false)) return
            if (attempt { publish(server, client(context), listOf(HaMessage(topics.availability, "offline"))) }) {
                prefs(context).edit().putBoolean("ha_online", false).apply()
                lastSent = null
            }
            onStatusChange?.invoke()
            return
        }
        val sensors = Sensor.entries.filter { sends(context, it) }.toSet()
        val controls = Control.entries.filter { allows(context, it) }.toSet()
        val published = prefs(context).getStringSet("ha_published", null).orEmpty()
        val removed = Control.entries.filter { it.key in published && it !in controls }.toSet()
        val values = read(context).filterKeys { it in sensors }.mapKeys { it.key.key } + states(context, controls)
        val summary = values.toString()
        val now = SystemClock.elapsedRealtime()
        if (!updateDue(summary != sentValues, sentAt?.let { now - it }, triedAt?.let { now - it })) return
        triedAt = now
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        val phone = HaPhone(name(context), Build.MANUFACTURER, Build.MODEL, version, Build.VERSION.RELEASE)
        val messages = mutableListOf(
            HaMessage(topics.config, discovery(id(context), phone, sensors, controls, removed).toString(), CONFIG_LIFE_S),
            HaMessage(topics.availability, "online"),
        )
        values.forEach { (key, value) -> messages.add(HaMessage(topics.state(key), value, STATE_LIFE_S)) }
        removed.forEach { messages.add(HaMessage(topics.state(it.key), "")) }
        Sensor.entries.filter { it !in sensors }.forEach { messages.add(HaMessage(topics.state(it), "")) }
        if (attempt { publish(server, client(context), messages) }) {
            prefs(context).edit().putBoolean("ha_online", true)
                .putStringSet("ha_published", controls.map { it.key }.toSet()).apply()
            sentValues = summary
            sentAt = now
            lastSent = System.currentTimeMillis()
        }
        onStatusChange?.invoke()
    }

    fun id(context: Context): String {
        prefs(context).getString("ha_id", null)?.let { return it }
        val bytes = ByteArray(4).also { SecureRandom().nextBytes(it) }
        val id = bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }
        prefs(context).edit().putString("ha_id", id).apply()
        return id
    }

    private fun <T> connected(
        server: HaServer,
        client: String,
        factory: SSLSocketFactory,
        use: (SSLSocket, (ByteArray) -> Unit, () -> MqttPacket) -> T,
    ): T {
        Socket().use { plain ->
            plain.connect(InetSocketAddress(server.host, server.port), 10_000)
            plain.soTimeout = 10_000
            (factory.createSocket(plain, server.host, server.port, true) as SSLSocket).use { socket ->
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                socket.startHandshake()
                val write = { bytes: ByteArray ->
                    socket.outputStream.write(bytes)
                    socket.outputStream.flush()
                }
                val next = {
                    val first = socket.inputStream.read()
                    if (first < 0) throw IOException("the server closed the connection")
                    Mqtt.read(socket.inputStream, first)
                }
                write(Mqtt.connect(client, server.user, server.password, 0))
                val connack = next()
                val code = if (connack.type == Mqtt.CONNACK) connack.body[1].toInt() and 0xFF else -1
                if (code == 0x86 || code == 0x87) throw IOException("the server refused the username or password")
                if (code != 0) throw IOException("the server refused the connection (code $code)")
                val result = use(socket, write, next)
                write(Mqtt.DISCONNECT_NORMAL)
                return result
            }
        }
    }

    fun publish(
        server: HaServer,
        client: String,
        messages: List<HaMessage>,
        factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    ) = connected(server, client, factory) { _, write, next ->
        messages.forEachIndexed { index, message ->
            val payload = message.payload.toByteArray(Charsets.UTF_8)
            write(
                if (message.retain) {
                    Mqtt.retain(message.topic, index + 1, payload, message.lifeSeconds)
                } else {
                    Mqtt.publish(message.topic, index + 1, payload, message.lifeSeconds)
                },
            )
            val ack = next()
            if (ack.type != Mqtt.PUBACK) throw IOException("unexpected reply from the server")
            if (ack.body.size > 2 && (ack.body[2].toInt() and 0xFF) >= 0x80) {
                throw IOException("the server doesn't let this login publish to ${message.topic}")
            }
        }
    }

    fun retained(
        server: HaServer,
        client: String,
        filter: String,
        factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    ): List<String> = connected(server, client, factory) { socket, write, next ->
        write(Mqtt.subscribe(1, filter))
        socket.soTimeout = COLLECT_MS
        val found = mutableListOf<String>()
        val until = SystemClock.elapsedRealtime() + COLLECT_MS
        try {
            while (SystemClock.elapsedRealtime() < until) {
                val packet = next()
                if (packet.type == Mqtt.SUBACK && (packet.body.last().toInt() and 0xFF) >= 0x80) {
                    throw IOException("the server doesn't let this login read $filter")
                }
                if (packet.type != Mqtt.PUBLISH) continue
                val publish = Mqtt.parsePublish(packet)
                found.add(String(publish.payload, Charsets.UTF_8))
                publish.id?.let { write(Mqtt.puback(it)) }
            }
        } catch (e: SocketTimeoutException) {
        }
        found
    }

    private fun states(context: Context, controls: Set<Control>): Map<String, String> {
        val audio = context.getSystemService(AudioManager::class.java)
        val values = mutableMapOf<String, String>()
        if (Control.FIND_PHONE in controls) values[Control.FIND_PHONE.key] = if (Ringer.ringing) "ON" else "OFF"
        if (Control.MIC_MUTE in controls) values[Control.MIC_MUTE.key] = if (audio.isMicrophoneMute) "ON" else "OFF"
        if (Control.VOLUME in controls) {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max > 0) values[Control.VOLUME.key] = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max).roundToInt().toString()
        }
        return values
    }

    fun refreshed(context: Context) {
        val app = context.applicationContext
        refresh(app)
        awake(app) {
            val server = server(app) ?: return@awake
            val result = HaMessage(HaTopics(id(app)).state(REFRESH_RESULT), if (error == null) "ok" else "failed", STATE_LIFE_S)
            attempt { publish(server, client(app), listOf(result)) }
        }
    }

    private fun read(context: Context): Map<Sensor, String> {
        val values = mutableMapOf<Sensor, String>()
        fun onOff(on: Boolean) = if (on) "ON" else "OFF"
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { battery ->
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) values[Sensor.BATTERY] = (level * 100f / scale).roundToInt().toString()
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            values[Sensor.CHARGING] = onOff(
                plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            )
            values[Sensor.CHARGER] = when (plugged) {
                BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                8 -> "dock"
                else -> "none"
            }
            val temperature = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (temperature != Int.MIN_VALUE) values[Sensor.TEMPERATURE] = (temperature / 10.0).toString()
        }
        val power = context.getSystemService(PowerManager::class.java)
        values[Sensor.POWER_SAVE] = onOff(power.isPowerSaveMode)
        values[Sensor.DOZE] = onOff(power.isDeviceIdleMode)
        values[Sensor.INTERACTIVE] = onOff(power.isInteractive)
        values[Sensor.APP_VERSION] = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
        values[Sensor.ANDROID_VERSION] = Build.VERSION.RELEASE
        val booted = Instant.now().minusMillis(SystemClock.elapsedRealtime()).truncatedTo(ChronoUnit.SECONDS)
        val boot = lastBoot?.takeIf { Duration.between(it, booted).abs().seconds <= 5 } ?: booted
        lastBoot = boot
        values[Sensor.LAST_BOOT] = boot.toString()
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        values[Sensor.NETWORK] = when {
            network == null -> "none"
            network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            network.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "none"
        }
        values[Sensor.RINGER] = when (context.getSystemService(AudioManager::class.java).ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "silent"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "normal"
        }
        runCatching { StatFs(Environment.getDataDirectory().path).availableBytes }.onSuccess {
            values[Sensor.STORAGE] = gigabytes(it)
        }
        return values
    }
}
