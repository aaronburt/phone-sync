package app.phonesync

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncLogTest {
    @After
    fun tearDown() {
        SyncLog.onChange = null
    }

    @Test
    fun prependsNewestEntriesAndNotifiesListener() {
        var notifications = 0
        SyncLog.onChange = { notifications++ }

        SyncLog.add("first-entry-marker")
        SyncLog.add("second-entry-marker")

        assertEquals(2, notifications)
        val lines = SyncLog.text().lines()
        val secondIdx = lines.indexOfFirst { it.contains("second-entry-marker") }
        val firstIdx = lines.indexOfFirst { it.contains("first-entry-marker") }
        assertTrue(secondIdx >= 0)
        assertTrue(firstIdx > secondIdx)
    }

    @Test
    fun capsLogAt200Entries() {
        for (i in 1..205) {
            SyncLog.add("cap-test-$i")
        }

        val lines = SyncLog.text().lines()
        assertEquals(200, lines.size)
        assertTrue(lines.first().endsWith("cap-test-205"))
        assertFalse(lines.any { it.endsWith("cap-test-1") })
        assertFalse(lines.any { it.endsWith("cap-test-5") })
        assertTrue(lines.last().endsWith("cap-test-6"))
    }
}
