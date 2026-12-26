package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionTest {
    @Test
    fun readsLocalAddresses() {
        assertEquals("192.168.1.20", parseHost(" 192.168.1.20 "))
        assertEquals("desk.local", parseHost("desk.local"))
        assertNull(parseHost(""))
        assertNull(parseHost("http://desk"))
        assertNull(parseHost("desk:1"))
        assertEquals(47821, parsePort("47821"))
        assertNull(parsePort("0"))
        assertNull(parsePort("65536"))
        assertNull(parsePort("abc"))
    }

    @Test
    fun readsRelayAddressesLikeThePc() {
        assertEquals("broker.example" to 443, parseRelayAddress("mqtts://broker.example:443/"))
        assertEquals("broker.example" to 8883, parseRelayAddress("broker.example"))
        for (bad in listOf("", "mqtt://broker.example:1883", "wss://broker.example", "broker.example:0", "a b:1")) {
            assertNull(bad, parseRelayAddress(bad))
        }
    }

    @Test
    fun cleansTheTopicPrefix() {
        assertEquals("mine", parseRelayPrefix(" /mine/ "))
        assertEquals("phonesync", parseRelayPrefix(""))
        assertNull(parseRelayPrefix("a/#"))
        assertNull(parseRelayPrefix("+"))
    }
}
