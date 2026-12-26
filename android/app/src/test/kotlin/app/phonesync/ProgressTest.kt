package app.phonesync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
    @Test
    fun onlyUnfinishedBarsCountAsProgress() {
        assertTrue(inProgress(10, 100, false))
        assertTrue(inProgress(0, 0, true))
        assertFalse(inProgress(100, 100, false))
        assertFalse(inProgress(0, 0, false))
    }

    @Test
    fun progressUpdatesAreSpacedOut() {
        val gate = ProgressGate(5_000)
        assertTrue(gate.allow("a", true, 1_000))
        assertFalse(gate.allow("a", true, 2_000))
        assertTrue(gate.allow("b", true, 2_000))
        assertTrue(gate.allow("a", true, 6_000))
        assertTrue(gate.allow("a", false, 6_100))
        assertTrue(gate.allow("a", true, 6_200))
        gate.forget("a")
        assertTrue(gate.allow("a", true, 6_300))
    }
}
