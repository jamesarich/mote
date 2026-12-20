package dev.mote.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

// Expected bytes are written out from PROTOCOL.md: type u8, length u32 big-endian, big-endian payload fields.
class WireTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun helloCarriesFlagsLimitsCodecsThenThePin() {
        assertContentEquals(
            bytes(
                0x01, 0, 0, 0, 14,
                0x01, 0x07, 0x80, 0x04, 0x38, 0x02, 0x01, 0x00,
                0x31, 0x32, 0x33, 0x34, 0x35, 0x36,
            ),
            Wire.hello("123456", listOf(Codec.H264, Codec.JPEG), wantCursor = true, maxWidth = 1920, maxHeight = 1080),
        )
    }

    @Test
    fun helloDefaultsToJpegWithNoCursorAndNoLimit() {
        assertContentEquals(
            bytes(0x01, 0, 0, 0, 9, 0x00, 0, 0, 0, 0, 0x01, 0x00, 0x31, 0x32),
            Wire.hello("12"),
        )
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
        assertContentEquals(bytes(0x06, 0, 0, 0, 3, 0x00, 0x68, 0x69), Wire.clipSet(ClipContent.text("hi")))
    }

    @Test
    fun clipEnableIsOneByte() {
        assertContentEquals(bytes(0x07, 0, 0, 0, 1, 0x01), Wire.clipEnable(true))
        assertContentEquals(bytes(0x07, 0, 0, 0, 1, 0x00), Wire.clipEnable(false))
    }

    @Test
    fun requestKeyframeIsEmpty() {
        assertContentEquals(bytes(0x08, 0, 0, 0, 0), Wire.requestKeyframe())
    }

    @Test
    fun selectDisplayIsABigEndianId() {
        assertContentEquals(bytes(0x09, 0, 0, 0, 4, 0x01, 0x02, 0x03, 0x04), Wire.selectDisplay(0x01020304))
    }

    @Test
    fun okNamesTheCodecThenTheCursorFlag() {
        assertContentEquals(bytes(0x11, 0, 0, 0, 2, 0x02, 0x01), Wire.ok(Codec.HEVC, true))
        assertContentEquals(bytes(0x11, 0, 0, 0, 2, 0x00, 0x00), Wire.ok(Codec.JPEG, false))
    }

    @Test
    fun deniedIsEmpty() {
        assertContentEquals(bytes(0x12, 0, 0, 0, 0), Wire.denied())
    }

    @Test
    fun frameIsFlagsThenPtsThenData() {
        assertContentEquals(
            bytes(0x10, 0, 0, 0, 11, 0x01, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0xAA, 0xBB),
            Wire.frame(true, 0x0102030405060708L, bytes(0xAA, 0xBB)),
        )
        assertContentEquals(
            bytes(0x10, 0, 0, 0, 10, 0x00, 0, 0, 0, 0, 0, 0, 0x03, 0xE8, 0xCC),
            Wire.frame(false, 1000, bytes(0xCC)),
        )
    }

    @Test
    fun clipIsUtf8() {
        assertContentEquals(bytes(0x13, 0, 0, 0, 3, 0x00, 0x68, 0x69), Wire.clip(ClipContent.text("hi")))
        assertContentEquals(
            bytes(0x13, 0, 0, 0, 4, 0x02, 0xFF, 0xD8, 0xFF),
            Wire.clip(ClipContent(ClipKind.JPEG, bytes(0xFF, 0xD8, 0xFF))),
        )
    }

    @Test
    fun displaysIsSelectedCountThenEntries() {
        assertContentEquals(
            bytes(
                0x14, 0, 0, 0, 28,
                0, 0, 0, 2, 2,
                0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 1, 1, 0x41,
                0, 0, 0, 2, 0x03, 0x20, 0x02, 0x58, 0, 2, 0x48, 0x49,
            ),
            Wire.displays(
                2,
                listOf(DisplayInfo(1, "A", 1920, 1080, true), DisplayInfo(2, "HI", 800, 600, false)),
            ),
        )
    }

    @Test
    fun cursorPosIsXYThenVisible() {
        assertContentEquals(
            bytes(0x15, 0, 0, 0, 9, 0x3F, 0, 0, 0, 0x3E, 0x80, 0, 0, 0x01),
            Wire.cursorPos(0.5f, 0.25f, true),
        )
    }

    @Test
    fun cursorShapeIsFormatHotspotSizeThenImage() {
        assertContentEquals(
            bytes(
                0x16, 0, 0, 0, 17,
                0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x02, 0x00, 0x01,
                0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80,
            ),
            Wire.cursorShape(CursorFormat.RGBA, 1, 0, 2, 1, bytes(0x10, 0x20, 0x30, 0x40, 0x50, 0x60, 0x70, 0x80)),
        )
        assertContentEquals(
            bytes(0x16, 0, 0, 0, 12, 0x01, 0, 0, 0, 0, 0x00, 0x10, 0x00, 0x10, 0x89, 0x50, 0x4E),
            Wire.cursorShape(CursorFormat.PNG, 0, 0, 16, 16, bytes(0x89, 0x50, 0x4E)),
        )
    }

    @Test
    fun payloadLengthReadsABigEndianHeader() {
        assertEquals(65536, Wire.payloadLength(bytes(0x10, 0x00, 0x01, 0x00, 0x00)))
        assertEquals(0x80, Wire.payloadLength(bytes(0x11, 0, 0, 0, 0x80)))
    }
}
