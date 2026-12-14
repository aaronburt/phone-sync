package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcTest {
    private val validKey = "0123456789abcdef0123456789abcdef"

    @Test
    fun parsesValidPairingLink() {
        val pc = parsePairingLink("phonesync://pair?h=192.168.1.42:47821&k=$validKey")
        assertEquals(Pc("192.168.1.42", 47821, validKey), pc)
    }

    @Test
    fun parsesReversedQueryParameterOrder() {
        val pc = parsePairingLink("phonesync://pair?k=$validKey&h=10.0.0.5:8080")
        assertEquals(Pc("10.0.0.5", 8080, validKey), pc)
    }

    @Test
    fun rejectsWrongSchemeOrHost() {
        assertNull(parsePairingLink("https://pair?h=192.168.1.42:47821&k=$validKey"))
        assertNull(parsePairingLink("phonesync://other?h=192.168.1.42:47821&k=$validKey"))
        assertNull(parsePairingLink("not a link"))
    }

    @Test
    fun rejectsInvalidHostOrPort() {
        assertNull(parsePairingLink("phonesync://pair?h=example.com:47821&k=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42&k=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:0&k=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:65536&k=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:abc&k=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821:1&k=$validKey"))
    }

    @Test
    fun rejectsInvalidOrMissingKey() {
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&k=0123456789abcdef"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&k=${validKey.uppercase()}"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&k=${validKey}00"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&k=zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
    }

    @Test
    fun rejectsMissingAddress() {
        assertNull(parsePairingLink("phonesync://pair?k=$validKey"))
    }
}
