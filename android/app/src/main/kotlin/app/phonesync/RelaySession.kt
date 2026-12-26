package app.phonesync

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class RelayConfig(val host: String, val port: Int, val user: String, val password: String, val prefix: String)

class RelayMessage(val sent: Long, val expires: Long, val kind: String, val body: String)

object RelayWire {
    val TO_PC = "relay to-pc".toByteArray()
    val TO_PHONE = "relay to-phone".toByteArray()

    fun topicId(key: String): String = MessageDigest.getInstance("SHA-256")
        .digest("phonesync relay topic $key".toByteArray())
        .take(16)
        .joinToString("") { "%02x".format(it) }

    fun seal(key: String, context: ByteArray, sent: Long, expires: Long, kind: String, body: String): ByteArray =
        Seal.seal(key, context, "$sent\n$expires\n$kind\n$body".toByteArray(Charsets.UTF_8))

    fun open(key: String, context: ByteArray, sealed: ByteArray): RelayMessage? {
        val plain = try {
            Seal.open(key, context, sealed).toString(Charsets.UTF_8)
        } catch (e: Exception) {
            return null
        }
        val parts = plain.split("\n", limit = 4)
        if (parts.size != 4) return null
        val sent = parts[0].toLongOrNull() ?: return null
        val expires = parts[1].toLongOrNull() ?: return null
        return RelayMessage(sent, expires, parts[2], parts[3])
    }
}

class RelaySession(
    val config: RelayConfig,
    val key: String,
    private val receive: (RelayMessage) -> Unit,
    private val closed: (RelaySession, String) -> Unit,
    private val factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) {
    private val id = RelayWire.topicId(key)
    private val inbox = "${config.prefix}/$id/to-phone"
    private val outbox = "${config.prefix}/$id/to-pc"
    private val answers = ConcurrentHashMap<Int, ArrayBlockingQueue<Int>>()
    private lateinit var socket: SSLSocket
    private var nextId = 2

    @Volatile
    var alive = false
        private set

    fun open() {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(config.host, config.port), CONNECT_MS)
            plain.soTimeout = CONNECT_MS
            socket = factory.createSocket(plain, config.host, config.port, true) as SSLSocket
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            socket.startHandshake()
            write(Mqtt.connect("ps-${id.take(16)}-phone", config.user, config.password, SESSION_S))
            val connack = next()
            val code = if (connack.type == Mqtt.CONNACK) connack.body[1].toInt() and 0xFF else -1
            if (code == 0x86 || code == 0x87) throw IOException("the broker refused the username or password")
            if (code != 0) throw IOException("the broker refused the connection (code $code)")
            write(Mqtt.subscribe(1, inbox))
        } catch (e: Exception) {
            plain.close()
            throw e
        }
        alive = true
        Thread({ read() }, "phonesync:relay").start()
    }

    fun publish(payload: ByteArray, lifeSeconds: Int, keep: Boolean) {
        val id = if (keep) takeId() else null
        val waitFor = id ?: PING_ID
        val answer = ArrayBlockingQueue<Int>(1)
        answers[waitFor] = answer
        try {
            write(Mqtt.publish(outbox, id, payload, lifeSeconds))
            if (!keep) write(Mqtt.PING)
            val code = answer.poll(ANSWER_MS, TimeUnit.MILLISECONDS)
            if (code == null) {
                close("the broker stopped answering")
                throw IOException("the broker stopped answering")
            }
            if (code == CLOSED) throw IOException("the connection to the broker was lost")
            if (code >= 0x80) throw IOException(REFUSED_TOPIC)
        } finally {
            answers.remove(waitFor)
        }
    }

    fun close(reason: String) {
        synchronized(this) {
            if (!alive) return
            alive = false
        }
        answers.values.forEach { it.offer(CLOSED) }
        try {
            socket.close()
        } catch (e: IOException) {
        }
        closed(this, reason)
    }

    @Synchronized
    private fun takeId(): Int {
        val id = nextId
        nextId = if (id >= 0xFFFF) 2 else id + 1
        return id
    }

    private fun write(bytes: ByteArray) {
        synchronized(socket) {
            socket.outputStream.write(bytes)
            socket.outputStream.flush()
        }
    }

    private fun next(): MqttPacket {
        val first = socket.inputStream.read()
        if (first < 0) throw IOException("the broker closed the connection")
        return Mqtt.read(socket.inputStream, first)
    }

    private fun read() {
        try {
            var pinged = false
            while (alive) {
                socket.soTimeout = if (pinged) ANSWER_MS.toInt() else IDLE_MS
                val first = try {
                    socket.inputStream.read()
                } catch (e: SocketTimeoutException) {
                    if (pinged) throw e
                    write(Mqtt.PING)
                    pinged = true
                    continue
                }
                if (first < 0) throw IOException("the broker closed the connection")
                socket.soTimeout = CONNECT_MS
                pinged = false
                handle(Mqtt.read(socket.inputStream, first))
            }
        } catch (e: Exception) {
            close(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun handle(packet: MqttPacket) {
        when (packet.type) {
            Mqtt.PUBLISH -> {
                val publish = Mqtt.parsePublish(packet)
                if (publish.topic == inbox) RelayWire.open(key, RelayWire.TO_PHONE, publish.payload)?.let(receive)
                publish.id?.let { write(Mqtt.puback(it)) }
            }
            Mqtt.PUBACK -> {
                val code = if (packet.body.size > 2) packet.body[2].toInt() and 0xFF else 0
                answers[Mqtt.short(packet.body, 0)]?.offer(code)
            }
            Mqtt.PINGRESP -> answers[PING_ID]?.offer(0)
            Mqtt.SUBACK -> if ((packet.body.last().toInt() and 0xFF) >= 0x80) throw IOException(REFUSED_TOPIC)
            Mqtt.DISCONNECT -> throw IOException("the broker ended the session")
        }
    }

    private companion object {
        const val CONNECT_MS = 10_000
        const val IDLE_MS = 540_000
        const val ANSWER_MS = 10_000L
        const val SESSION_S = 7 * 24 * 60 * 60
        const val PING_ID = 0
        const val CLOSED = -1
        const val REFUSED_TOPIC = "the broker doesn't let this login use these topics"
    }
}
