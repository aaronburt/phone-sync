package app.phonesync

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

class MqttPacket(val first: Int, val body: ByteArray) {
    val type: Int get() = first shr 4
}

class MqttPublish(val topic: String, val id: Int?, val payload: ByteArray)

object Mqtt {
    const val CONNACK = 2
    const val PUBLISH = 3
    const val PUBACK = 4
    const val SUBACK = 9
    const val PINGRESP = 13
    const val DISCONNECT = 14

    private const val MAX_PACKET = 1024 * 1024

    val PING = byteArrayOf(0xC0.toByte(), 0)

    fun connect(client: String, user: String, password: String, sessionSeconds: Int, will: Pair<String, String>? = null): ByteArray = packet(0x10) {
        text("MQTT")
        write(5)
        write((if (user.isEmpty()) 0 else 0x80) or (if (password.isEmpty()) 0 else 0x40) or (if (will == null) 0 else 0x2C))
        short(0)
        write(5)
        write(0x11)
        int(sessionSeconds)
        text(client)
        if (will != null) {
            write(0)
            text(will.first)
            text(will.second)
        }
        if (user.isNotEmpty()) text(user)
        if (password.isNotEmpty()) text(password)
    }

    fun subscribe(id: Int, topic: String): ByteArray = packet(0x82) {
        short(id)
        write(0)
        text(topic)
        write(1)
    }

    fun publish(topic: String, id: Int?, payload: ByteArray, lifeSeconds: Int): ByteArray = packet(if (id == null) 0x30 else 0x32) {
        text(topic)
        if (id != null) short(id)
        write(5)
        write(0x02)
        int(lifeSeconds)
        write(payload)
    }

    fun retain(topic: String, id: Int, payload: ByteArray, lifeSeconds: Int = 0): ByteArray = packet(0x33) {
        text(topic)
        short(id)
        if (lifeSeconds > 0) {
            write(5)
            write(0x02)
            int(lifeSeconds)
        } else {
            write(0)
        }
        write(payload)
    }

    val DISCONNECT_NORMAL = byteArrayOf(0xE0.toByte(), 0)

    fun puback(id: Int): ByteArray = packet(0x40) { short(id) }

    fun read(input: InputStream, first: Int): MqttPacket {
        var length = 0
        var shift = 0
        while (true) {
            val byte = byte(input)
            length = length or ((byte and 127) shl shift)
            if (byte < 128) break
            shift += 7
            if (shift > 21) throw IOException("unreadable message from the broker")
        }
        if (length > MAX_PACKET) throw IOException("the broker sent a message that is too large")
        val body = ByteArray(length)
        var at = 0
        while (at < length) {
            val count = input.read(body, at, length - at)
            if (count < 0) throw EOFException("the broker closed the connection")
            at += count
        }
        return MqttPacket(first, body)
    }

    fun parsePublish(packet: MqttPacket): MqttPublish {
        val body = packet.body
        val length = short(body, 0)
        val topic = String(body, 2, length, Charsets.UTF_8)
        var at = 2 + length
        var id: Int? = null
        if (packet.first and 0x06 != 0) {
            id = short(body, at)
            at += 2
        }
        var properties = 0
        var shift = 0
        while (true) {
            val byte = body[at++].toInt() and 0xFF
            properties = properties or ((byte and 127) shl shift)
            if (byte < 128) break
            shift += 7
        }
        return MqttPublish(topic, id, body.copyOfRange(at + properties, body.size))
    }

    fun short(bytes: ByteArray, at: Int): Int = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)

    private fun byte(input: InputStream): Int = input.read().also { if (it < 0) throw EOFException("the broker closed the connection") }

    private fun packet(first: Int, fill: ByteArrayOutputStream.() -> Unit): ByteArray {
        val body = ByteArrayOutputStream().apply(fill)
        val out = ByteArrayOutputStream()
        out.write(first)
        var length = body.size()
        do {
            val byte = length % 128
            length /= 128
            out.write(if (length > 0) byte or 128 else byte)
        } while (length > 0)
        body.writeTo(out)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.short(value: Int) {
        write(value shr 8 and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.int(value: Int) {
        short(value ushr 16)
        short(value)
    }

    private fun ByteArrayOutputStream.text(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        short(bytes.size)
        write(bytes)
    }
}
