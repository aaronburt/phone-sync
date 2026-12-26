package app.phonesync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun updatesAreSpacedOut() {
        assertTrue(updateDue(false, null, null))
        assertFalse(updateDue(true, null, 5_000))
        assertTrue(updateDue(true, 40_000, 40_000))
        assertFalse(updateDue(false, 40_000, 40_000))
        assertTrue(updateDue(false, 300_000, 300_000))
    }
}
