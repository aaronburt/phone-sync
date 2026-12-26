package app.phonesync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class RelayTest {
    private val key = "0123456789abcdef0123456789abcdef"

    private fun parse(wire: ByteArray): MqttPacket {
        val input = ByteArrayInputStream(wire)
        return Mqtt.read(input, input.read())
    }

    @Test
    fun theTopicMatchesThePc() {
        assertEquals("1b236430f42d0200882a4c74f48c248d", RelayWire.topicId(key))
    }

    @Test
    fun publishedMessagesReadBack() {
        val payload = ByteArray(100_000) { 7 }
        val publish = Mqtt.parsePublish(parse(Mqtt.publish("a/b", 9, payload, 60)))
        assertEquals("a/b", publish.topic)
        assertEquals(9, publish.id)
        assertArrayEquals(payload, publish.payload)
        assertNull(Mqtt.parsePublish(parse(Mqtt.publish("a/b", null, payload, 60))).id)
    }

    @Test
    fun envelopesOpenOnlyForTheirDirectionAndKey() {
        val sealed = RelayWire.seal(key, RelayWire.TO_PHONE, 5, 10, "commands", "a\nb")
        val message = RelayWire.open(key, RelayWire.TO_PHONE, sealed)!!
        assertEquals(5L, message.sent)
        assertEquals(10L, message.expires)
        assertEquals("commands", message.kind)
        assertEquals("a\nb", message.body)
        assertNull(RelayWire.open(key, RelayWire.TO_PC, sealed))
        assertNull(RelayWire.open("f".repeat(32), RelayWire.TO_PHONE, sealed))
    }
}
