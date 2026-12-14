package app.phonesync

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class IconsTest {
    @Test
    fun argbIntsBecomeRgbaBytes() {
        val red = 0x80FF0000.toInt() // half transparent red
        val green = 0xFF00FF00.toInt()
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0, 0, 0x80.toByte(), 0, 0xFF.toByte(), 0, 0xFF.toByte()),
            Icons.toRgba(intArrayOf(red, green)),
        )
    }
}
