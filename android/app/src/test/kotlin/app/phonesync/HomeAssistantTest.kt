package app.phonesync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantTest {
    @Test
    fun retainedMessagesCarryNoExpiry() {
        val wire = Mqtt.retain("a", 3, "x".toByteArray())
        assertArrayEquals(byteArrayOf(0x33, 7, 0, 1, 'a'.code.toByte(), 0, 3, 0, 'x'.code.toByte()), wire)
    }

    @Test
    fun topicsAreSatellitesOwn() {
        val topics = HaTopics("ab12cd34")
        assertEquals("homeassistant/device/satellite_ab12cd34/config", topics.config)
        assertEquals("satellite/ab12cd34/availability", topics.availability)
        assertEquals("satellite/ab12cd34/state/battery", topics.state(Sensor.BATTERY))
        assertEquals("181.39", gigabytes(181_390_123_008))
    }

    @Test
    fun repeatsAndUnsentRemovalsAreDropped() {
        val repeats = RepeatFilter()
        assertTrue(repeats.posted("k", "same", 0))
        assertFalse(repeats.posted("k", "same", 5_000))
        assertTrue(repeats.posted("k", "same", 20_000))
        assertTrue(repeats.removed("k"))
        assertFalse(repeats.removed("k"))
    }

    @Test
    fun commandsAcceptOnlyTheirOwnPayloads() {
        assertTrue((parseCommand("ring", "on") as HaCommand.Ring).on)
        assertEquals(40, (parseCommand("volume", "40") as HaCommand.Volume).percent)
        assertNull(parseCommand("volume", "101"))
        assertNull(parseCommand("refresh", "ON"))
        assertTrue(parseCommand("lock", "PRESS") is HaCommand.Lock)
        assertNull(parseCommand("wipe", "PRESS"))
        assertEquals("answered_elsewhere", callType(7))
    }

    @Test
    fun aConnectionCanLeaveAnOfflineNotice() {
        val wire = Mqtt.connect("c", "", "", 0, "t" to "off")
        assertEquals(0x2C, wire[9].toInt())
        assertArrayEquals(byteArrayOf(0, 0, 1, 't'.code.toByte(), 0, 3) + "off".toByteArray(), wire.copyOfRange(wire.size - 9, wire.size))
    }

    @Test
    fun updatesAreSpacedOut() {
        assertTrue(updateDue(false, null, null))
        assertFalse(updateDue(true, null, 5_000))
        assertTrue(updateDue(true, 40_000, 40_000))
        assertFalse(updateDue(false, 40_000, 40_000))
        assertTrue(updateDue(false, 300_000, 300_000))
    }
}
