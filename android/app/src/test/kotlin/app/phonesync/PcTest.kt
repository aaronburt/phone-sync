package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcTest {
    private val validKey = "0123456789abcdef0123456789abcdef"

    @Test
    fun parsesValidPairingLink() {
        val pc = parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=$validKey")
        assertEquals(Pc("192.168.1.42", 47821, validKey), pc)
    }

    @Test
    fun parsesReversedQueryParameterOrder() {
        val pc = parsePairingLink("phonesync://pair?s=$validKey&h=10.0.0.5:8080")
        assertEquals(Pc("10.0.0.5", 8080, validKey), pc)
    }

    @Test
    fun rejectsWrongSchemeOrHost() {
        assertNull(parsePairingLink("https://pair?h=192.168.1.42:47821&s=$validKey"))
        assertNull(parsePairingLink("phonesync://other?h=192.168.1.42:47821&s=$validKey"))
        assertNull(parsePairingLink("not a link"))
    }

    @Test
    fun rejectsInvalidHostOrPort() {
        assertNull(parsePairingLink("phonesync://pair?h=example.com:47821&s=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42&s=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:0&s=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:65536&s=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:abc&s=$validKey"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821:1&s=$validKey"))
    }

    @Test
    fun rejectsInvalidOrMissingKey() {
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=0123456789abcdef"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=${validKey.uppercase()}"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=${validKey}00"))
        assertNull(parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
    }

    @Test
    fun readsRelaySettingsFromTheLink() {
        val pc = parsePairingLink("phonesync://pair?h=192.168.1.42:47821&s=$validKey&r=broker.example:443&u=user&p=p%26w%20%3D%2B%25")
        assertEquals(RelayConfig("broker.example", 443, "user", "p&w =+%", DEFAULT_PREFIX), pc?.relay)
    }

    @Test
    fun pairsWithoutARelayWhenItsPartIsAbsentOrDamaged() {
        val link = "phonesync://pair?h=192.168.1.42:47821&s=$validKey"
        assertEquals(Pc("192.168.1.42", 47821, validKey), parsePairingLink(link))
        assertEquals(Pc("192.168.1.42", 47821, validKey), parsePairingLink("$link&r=bad%20host:1"))
        assertEquals(Pc("192.168.1.42", 47821, validKey), parsePairingLink("$link&r=broker.example:443&p=%zz"))
    }

    @Test
    fun rejectsMissingAddress() {
        assertNull(parsePairingLink("phonesync://pair?s=$validKey"))
    }
}
