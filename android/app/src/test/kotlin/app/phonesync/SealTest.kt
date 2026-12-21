package app.phonesync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.crypto.AEADBadTagException

class SealTest {
    private val key = "0123456789abcdef0123456789abcdef"
    private val context = "/events 1700000000000".toByteArray()
    private val plain = "H\u00e9llo from a test \ud83d\udc4b"
    private val vector = "000102030405060708090a0b1f2a4517c18205829379f1e9a1fa37edc4e033ff7172a1c216ab82569ad1d848053ac9d583b085"

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun matchesTheVectorThePcIsTestedWith() {
        val sealed = Seal.sealWith(key, ByteArray(12) { it.toByte() }, context, plain.toByteArray())
        assertEquals(vector, hex(sealed))
        assertEquals(plain, Seal.open(key, context, sealed).toString(Charsets.UTF_8))
    }

    @Test
    fun refusesAChangedMessageOrContext() {
        val sealed = Seal.seal(key, context, plain.toByteArray())
        assertThrows(AEADBadTagException::class.java) { Seal.open(key, "/clipboard 1".toByteArray(), sealed) }
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { Seal.open(key, context, sealed) }
    }

    @Test
    fun hidesTheText() {
        assertFalse(hex(Seal.seal(key, context, "secret".toByteArray())).contains(hex("secret".toByteArray())))
    }
}
