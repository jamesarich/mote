package dev.mote.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

// Expected bytes are written out from PROTOCOL.md: type u8, length u32 big-endian, big-endian payload fields.
class WireTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun helloCarriesThePinAfterTheHeader() {
        assertContentEquals(bytes(0x01, 0, 0, 0, 6, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36), Wire.hello("123456"))
    }

    @Test
    fun pointerIsActionButtonThenXAndYAsBigEndianFloats() {
        // 0.5f is 0x3F000000 and 0.25f is 0x3E800000.
        assertContentEquals(
            bytes(0x02, 0, 0, 0, 10, 0x01, 0x02, 0x3F, 0, 0, 0, 0x3E, 0x80, 0, 0),
            Wire.pointer(Pointer.DOWN, Pointer.MIDDLE, 0.5f, 0.25f),
        )
    }

    @Test
    fun scrollIsDxThenDy() {
        // 1f is 0x3F800000 and -2f is 0xC0000000.
        assertContentEquals(bytes(0x03, 0, 0, 0, 8, 0x3F, 0x80, 0, 0, 0xC0, 0, 0, 0), Wire.scroll(1f, -2f))
    }

    @Test
    fun keyIsDownFlagThenBigEndianKeycode() {
        assertContentEquals(bytes(0x04, 0, 0, 0, 5, 0x01, 0, 0, 0, 0x42), Wire.key(true, 66))
        assertContentEquals(bytes(0x04, 0, 0, 0, 5, 0x00, 0, 0, 0x01, 0x02), Wire.key(false, 0x0102))
    }

    @Test
    fun textAndClipboardAreUtf8() {
        assertContentEquals(bytes(0x05, 0, 0, 0, 3, 0xC3, 0xA9, 0x0A), Wire.text("\u00e9\n"))
        assertContentEquals(bytes(0x06, 0, 0, 0, 2, 0x68, 0x69), Wire.clipSet("hi"))
    }

    @Test
    fun clipEnableIsOneByte() {
        assertContentEquals(bytes(0x07, 0, 0, 0, 1, 0x01), Wire.clipEnable(true))
        assertContentEquals(bytes(0x07, 0, 0, 0, 1, 0x00), Wire.clipEnable(false))
    }

    @Test
    fun payloadLengthReadsABigEndianHeader() {
        assertEquals(65536, Wire.payloadLength(bytes(0x10, 0x00, 0x01, 0x00, 0x00)))
        assertEquals(0x80, Wire.payloadLength(bytes(0x11, 0, 0, 0, 0x80)))
    }
}
