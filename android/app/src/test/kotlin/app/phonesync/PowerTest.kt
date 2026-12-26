package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Test

class PowerTest {
    private fun auto(plugged: Boolean = false, percent: Int? = 80, saver: Boolean = false, screenOn: Boolean = false) =
        powerLevel(Mode.AUTO, plugged, percent, saver, screenOn)

    @Test
    fun chargingHoldsTheConnectionWhateverElseIsTrue() {
        assertEquals(Level.HELD, auto(plugged = true))
        assertEquals(Level.HELD, auto(plugged = true, percent = 3, saver = true))
    }

    @Test
    fun onBatteryItIsLiveOnlyWhileTheScreenIsOn() {
        assertEquals(Level.LIVE, auto(screenOn = true))
        assertEquals(Level.SLEEP, auto(screenOn = false))
        assertEquals(Level.LIVE, auto(percent = null, screenOn = true))
    }

    @Test
    fun lowBatteryOrBatterySaverSleeps() {
        assertEquals(Level.SLEEP, auto(percent = 20, screenOn = true))
        assertEquals(Level.LIVE, auto(percent = 21, screenOn = true))
        assertEquals(Level.SLEEP, auto(saver = true, screenOn = true))
    }

    @Test
    fun theFixedModesIgnoreTheBattery() {
        assertEquals(Level.HELD, powerLevel(Mode.ALWAYS, false, 1, true, false))
        assertEquals(Level.SLEEP, powerLevel(Mode.TRIGGER, true, 100, false, true))
    }
}
