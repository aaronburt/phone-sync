package app.phonesync

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import kotlin.math.roundToInt

object HomeAssistantLink {
    private const val CONNECT_MS = 10_000
    private const val IDLE_MS = 540_000
    private const val RETRY_MS = 60_000L
    private const val AWAKE_MS = 15_000L
    private const val RING_MS = 600_000L
    private const val BIRTH = "homeassistant/status"

    private val handler = Handler(Looper.getMainLooper())
    private var current: Thread? = null
    private var socket: Socket? = null

    @Synchronized
    fun ensure(context: Context) {
        if (!KeepAlive.running || !HomeAssistant.wantsLink(context) || current?.isAlive == true) return
        val server = HomeAssistant.server(context) ?: return
        val app = context.applicationContext
        current = Thread({ listen(app, server) }, "phonesync:ha-link").apply { start() }
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        current = null
        socket?.close()
        socket = null
    }

    @Synchronized
    private fun hold(plain: Socket): Boolean {
        if (current != Thread.currentThread()) return false
        socket = plain
        return true
    }

    @Synchronized
    private fun lost(context: Context, reason: String) {
        if (current != Thread.currentThread()) return
        current = null
        SyncLog.add("Home Assistant link closed: $reason")
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ ensure(context) }, RETRY_MS)
    }

    private fun listen(context: Context, server: HaServer) {
        val wake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phonesync:ha-command")
        val id = HomeAssistant.id(context)
        val topics = HaTopics(id)
        try {
            Socket().use { plain ->
                if (!hold(plain)) return
                plain.connect(InetSocketAddress(server.host, server.port), CONNECT_MS)
                plain.soTimeout = CONNECT_MS
                val factory = HaTls.factory(context)
                val tls = factory.createSocket(plain, server.host, server.port, true) as SSLSocket
                tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                tls.startHandshake()
                fun write(bytes: ByteArray) {
                    tls.outputStream.write(bytes)
                    tls.outputStream.flush()
                }
                fun read(first: Int): MqttPacket {
                    if (first < 0) throw IOException("the server closed the connection")
                    return Mqtt.read(tls.inputStream, first)
                }
                write(Mqtt.connect("phonesync-link-$id", server.user, server.password, 0, topics.availability to "offline"))
                val connack = read(tls.inputStream.read())
                if (connack.type != Mqtt.CONNACK || connack.body[1].toInt() != 0) throw IOException("the server refused the connection")
                write(Mqtt.subscribe(1, topics.commands + "#"))
                write(Mqtt.subscribe(2, BIRTH))
                HomeAssistant.refresh(context)
                var pinged = false
                while (true) {
                    plain.soTimeout = if (pinged) CONNECT_MS else IDLE_MS
                    val first = try {
                        tls.inputStream.read()
                    } catch (e: SocketTimeoutException) {
                        if (pinged) throw e
                        write(Mqtt.PING)
                        pinged = true
                        continue
                    }
                    pinged = false
                    plain.soTimeout = CONNECT_MS
                    val packet = read(first)
                    if (packet.type == Mqtt.SUBACK && (packet.body.last().toInt() and 0xFF) >= 0x80) {
                        throw IOException("the server doesn't let this login read the command topics")
                    }
                    if (packet.type == Mqtt.DISCONNECT) throw IOException("the server ended the session")
                    if (packet.type != Mqtt.PUBLISH) continue
                    wake.acquire(AWAKE_MS)
                    val publish = Mqtt.parsePublish(packet)
                    publish.id?.let { write(Mqtt.puback(it)) }
                    val payload = String(publish.payload, Charsets.UTF_8)
                    if (publish.topic == BIRTH) {
                        if (payload == "online") HomeAssistant.refresh(context)
                    } else if (publish.topic.startsWith(topics.commands) && packet.first and 1 == 0) {
                        val command = parseCommand(publish.topic.removePrefix(topics.commands), payload)
                        if (command != null) handler.post { carryOut(context, command) }
                    }
                }
            }
        } catch (e: Exception) {
            lost(context, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun carryOut(context: Context, command: HaCommand) {
        if (!HomeAssistant.enabled(context) || Share.paused(context) || !HomeAssistant.allows(context, command.control)) return
        SyncLog.add("from Home Assistant: ${command.control.action}")
        val audio = context.getSystemService(AudioManager::class.java)
        try {
            when (command) {
                is HaCommand.Ring -> if (command.on) Ringer.start(context, RING_MS)?.let { SyncLog.add(it) } else Ringer.stop(context)
                is HaCommand.Volume -> {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (command.percent * max / 100f).roundToInt(), 0)
                }
                is HaCommand.Mute -> audio.isMicrophoneMute = command.on
                HaCommand.Locate -> {
                    HaLocator.find(context)
                    return
                }
                HaCommand.Lock -> {
                    HomeAssistant.locked(context, HaAdmin.lock(context))
                    return
                }
                HaCommand.Refresh -> {
                    HomeAssistant.refreshed(context)
                    return
                }
            }
        } catch (e: SecurityException) {
            SyncLog.add("the phone refused it: ${e.message}")
        }
        HomeAssistant.refresh(context)
    }
}
