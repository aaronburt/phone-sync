package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
    @Test
    fun parsesMajorMinorVersions() {
        assertEquals(1_000_002L, Update.parseVersion("1.2"))
        assertEquals(1_000_010L, Update.parseVersion("1.10"))
        assertEquals(2_000_000L, Update.parseVersion("2.0"))
        assertEquals(0L, Update.parseVersion("0.0"))
    }

    @Test
    fun preservesNumericOrdering() {
        val v1_2 = Update.parseVersion("1.2")
        val v1_10 = Update.parseVersion("1.10")
        val v1_99 = Update.parseVersion("1.99")
        val v2_0 = Update.parseVersion("2.0")
        assertNotNull(v1_2)
        assertNotNull(v1_10)
        assertNotNull(v1_99)
        assertNotNull(v2_0)
        assertTrue(v1_10!! > v1_2!!)
        assertTrue(v2_0!! > v1_99!!)
    }

    @Test
    fun rejectsInvalidVersionStrings() {
        assertNull(Update.parseVersion("0.0-dev"))
        assertNull(Update.parseVersion(""))
        assertNull(Update.parseVersion("1"))
        assertNull(Update.parseVersion("a.b"))
        assertNull(Update.parseVersion("1.b"))
    }

    @Test
    fun asksForTheApkTheReleaseWorkflowPublishes() {
        assertEquals("phonesync-android-v1.2.apk", Update.apkName("1.2"))
    }

    @Test
    fun onlyDownloadsFromThisRepositorysReleases() {
        assertTrue(Update.trustedDownload("https://github.com/aaronburt/phone-sync/releases/download/android-v1.2/phonesync-android-v1.2.apk"))
        assertFalse(Update.trustedDownload("https://evil.example/phonesync.apk"))
        assertFalse(Update.trustedDownload("http://github.com/aaronburt/phone-sync/releases/download/x/y.apk"))
        assertFalse(Update.trustedDownload("https://github.com/someone-else/phone-sync/releases/download/x/y.apk"))
    }
}
