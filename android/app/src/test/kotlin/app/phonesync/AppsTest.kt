package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Test

class AppsTest {
    @Test
    fun turningAppsOffAndOn() {
        val off = Apps.withAllowed(emptySet(), "a.b", false)
        assertEquals(setOf("a.b"), off)
        assertEquals(setOf("a.b", "c.d"), Apps.withAllowed(off, "c.d", false))
        assertEquals(emptySet<String>(), Apps.withAllowed(off, "a.b", true))
        assertEquals(off, Apps.withAllowed(off, "a.b", false))
    }
}
