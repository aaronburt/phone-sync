package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventsTest {
    @Test
    fun batteryPercentIsNullWhenUnknown() {
        assertEquals(87, batteryPercent(87))
        assertEquals(100, batteryPercent(100))
        assertNull(batteryPercent(0))
        assertNull(batteryPercent(Int.MIN_VALUE))
        assertNull(batteryPercent(101))
    }
}
