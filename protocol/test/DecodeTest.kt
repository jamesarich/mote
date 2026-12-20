package dev.mote.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// Payloads are written out from PROTOCOL.md, not produced by the encoders.
class DecodeTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun client(type: Int, vararg payload: Int) = Decode.client(type, bytes(*payload))

    private fun host(type: Int, vararg payload: Int) = Decode.host(type, bytes(*payload))

    @Test
    fun clientMessagesParse() {
        assertEquals(
            ClientMessage.Hello("12", listOf(1, 0), true, 1920, 1080),
            client(Msg.HELLO, 0x01, 0x07, 0x80, 0x04, 0x38, 0x02, 0x01, 0x00, 0x31, 0x32),
        )
        assertEquals(
            ClientMessage.PointerEvent(Pointer.DOWN, Pointer.MIDDLE, 0.5f, 0.25f),
            client(Msg.POINTER, 0x01, 0x02, 0x3F, 0, 0, 0, 0x3E, 0x80, 0, 0),
        )
        assertEquals(ClientMessage.ScrollEvent(1f, -2f), client(Msg.SCROLL, 0x3F, 0x80, 0, 0, 0xC0, 0, 0, 0))
        assertEquals(ClientMessage.KeyEvent(true, 66), client(Msg.KEY, 0x01, 0, 0, 0, 0x42))
        assertEquals(ClientMessage.TextInput("\u00e9\n"), client(Msg.TEXT, 0xC3, 0xA9, 0x0A))
        assertEquals(ClientMessage.ClipSet(ClipContent.text("hi")), client(Msg.CLIP_SET, 0, 0x68, 0x69))
        assertEquals(ClientMessage.ClipEnable(true), client(Msg.CLIP_ENABLE, 1))
        assertEquals(ClientMessage.RequestKeyframe, client(Msg.REQUEST_KEYFRAME))
        assertEquals(ClientMessage.SelectDisplay(0x01020304), client(Msg.SELECT_DISPLAY, 1, 2, 3, 4))
    }

    @Test
    fun hostMessagesParse() {
        assertEquals(HostMessage.Ok(Codec.HEVC, true), host(Msg.OK, 0x02, 0x01))
        assertEquals(HostMessage.Denied, host(Msg.DENIED))
        assertEquals(
            HostMessage.Frame(true, 0x0102030405060708L, bytes(0xAA, 0xBB)),
            host(Msg.FRAME, 0x01, 1, 2, 3, 4, 5, 6, 7, 8, 0xAA, 0xBB),
        )
        assertEquals(HostMessage.Clip(ClipContent.text("hi")), host(Msg.CLIP, 0, 0x68, 0x69))
        assertEquals(
            HostMessage.Displays(
                2,
                listOf(DisplayInfo(1, "A", 1920, 1080, true), DisplayInfo(2, "HI", 800, 600, false)),
            ),
            host(
                Msg.DISPLAYS,
                0, 0, 0, 2, 2,
                0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 1, 1, 0x41,
                0, 0, 0, 2, 0x03, 0x20, 0x02, 0x58, 0, 2, 0x48, 0x49,
            ),
        )
        assertEquals(HostMessage.CursorPos(0.5f, 0.25f, true), host(Msg.CURSOR_POS, 0x3F, 0, 0, 0, 0x3E, 0x80, 0, 0, 1))
        assertEquals(
            HostMessage.CursorShape(CursorFormat.RGBA, 1, 0, 2, 1, bytes(1, 2, 3, 4, 5, 6, 7, 8)),
            host(Msg.CURSOR_SHAPE, 0, 0, 1, 0, 0, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8),
        )
        assertNotNull(host(Msg.CURSOR_SHAPE, 1, 0, 0, 0, 0, 0, 16, 0, 16, 0x89))
    }

    @Test
    fun lengthLimitsThePayloadInsideALargerBuffer() {
        val buffer = bytes(0x00, 0x69, 0x21)
        assertEquals(ClientMessage.ClipSet(ClipContent.text("i")), Decode.client(Msg.CLIP_SET, buffer, 2))
        assertEquals(HostMessage.Clip(ClipContent.text("i")), Decode.host(Msg.CLIP, buffer, 2))
        assertEquals(HostMessage.Frame(false, 0, bytes(9)), Decode.host(Msg.FRAME, bytes(0, 0, 0, 0, 0, 0, 0, 0, 0, 9, 9, 9), 10))
    }

    @Test
    fun unknownAndWrongDirectionTypesAreNull() {
        assertNull(client(0))
        assertNull(client(Msg.OK, 0, 0))
        assertNull(client(255))
        assertNull(host(0))
        assertNull(host(Msg.HELLO, 0, 0, 0, 0, 0, 0))
        assertNull(host(255))
    }

    @Test
    fun malformedHelloIsNull() {
        assertNull(client(Msg.HELLO, 0, 0, 0, 0, 0))
        assertNull(client(Msg.HELLO, 0x02, 0, 0, 0, 0, 0))
        assertNull(client(Msg.HELLO, 0, 0, 0, 0, 0, 4, 0, 1, 2, 0))
        assertNull(client(Msg.HELLO, 0, 0, 0, 0, 0, 1, 3))
        assertNull(client(Msg.HELLO, 0, 0, 0, 0, 0, 2, 0))
        assertNull(client(Msg.HELLO, 0, 0, 0, 0, 0, 0, 0xFF))
        assertNull(Decode.client(Msg.HELLO, bytes(0, 0, 0, 0, 0, 0) + ByteArray(65) { 0x31 }))
    }

    @Test
    fun helloWithNoCodecsAndMaxPinParses() {
        assertEquals(
            ClientMessage.Hello("1".repeat(64), emptyList(), false, 0, 0),
            Decode.client(Msg.HELLO, bytes(0, 0, 0, 0, 0, 0) + ByteArray(64) { 0x31 }),
        )
    }

    @Test
    fun malformedInputMessagesAreNull() {
        assertNull(client(Msg.POINTER, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.POINTER, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.POINTER, 3, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.POINTER, 0, 3, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.SCROLL, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.SCROLL, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(client(Msg.KEY, 1, 0, 0, 0))
        assertNull(client(Msg.KEY, 1, 0, 0, 0, 0, 0))
        assertNull(client(Msg.KEY, 2, 0, 0, 0, 0))
    }

    @Test
    fun malformedTextAndClipboardAreNull() {
        assertNull(client(Msg.TEXT, 0xC3))
        assertNull(client(Msg.CLIP_SET, 0, 0xFF))
        assertNull(Decode.client(Msg.TEXT, ByteArray(MAX_TEXT_BYTES + 1) { 0x61 }))
        assertEquals(
            ClientMessage.TextInput("a".repeat(MAX_TEXT_BYTES)),
            Decode.client(Msg.TEXT, ByteArray(MAX_TEXT_BYTES) { 0x61 }),
        )
        assertNull(client(Msg.CLIP_ENABLE))
        assertNull(client(Msg.CLIP_ENABLE, 1, 1))
        assertNull(client(Msg.CLIP_ENABLE, 2))
        assertNull(client(Msg.REQUEST_KEYFRAME, 0))
        assertNull(client(Msg.SELECT_DISPLAY, 0, 0, 1))
        assertNull(client(Msg.SELECT_DISPLAY, 0, 0, 0, 0, 1))
    }

    @Test
    fun malformedOkDeniedAndClipAreNull() {
        assertNull(host(Msg.OK, 0))
        assertNull(host(Msg.OK, 0, 0, 0))
        assertNull(host(Msg.OK, 3, 0))
        assertNull(host(Msg.OK, 0, 2))
        assertNull(host(Msg.DENIED, 0))
        assertNull(host(Msg.CLIP, 0, 0xC3))
    }

    @Test
    fun malformedFrameIsNull() {
        assertNull(host(Msg.FRAME, 1, 0, 0, 0, 0, 0, 0, 0))
        assertNull(host(Msg.FRAME, 2, 0, 0, 0, 0, 0, 0, 0, 0))
    }

    @Test
    fun malformedDisplaysIsNull() {
        val one = intArrayOf(0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 1, 1, 0x41)
        assertNull(host(Msg.DISPLAYS, 0, 0, 0))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 1, *one.copyOfRange(0, 10)))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 1, *one, 0))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 2, *one))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 1, 0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 2, 1, 0x41))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 1, 0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 1, 2, 0x41))
        assertNull(host(Msg.DISPLAYS, 0, 0, 0, 1, 1, 0, 0, 0, 1, 0x07, 0x80, 0x04, 0x38, 1, 1, 0xFF))
        assertEquals(HostMessage.Displays(7, emptyList()), host(Msg.DISPLAYS, 0, 0, 0, 7, 0))
    }

    @Test
    fun malformedCursorMessagesAreNull() {
        assertNull(host(Msg.CURSOR_POS, 0, 0, 0, 0, 0, 0, 0, 0))
        assertNull(host(Msg.CURSOR_POS, 0, 0, 0, 0, 0, 0, 0, 0, 2))
        assertNull(host(Msg.CURSOR_POS, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        // RGBA 2x1 needs 8 bytes of image.
        assertNull(host(Msg.CURSOR_SHAPE, 0, 0, 0, 0, 0, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7))
        assertNull(host(Msg.CURSOR_SHAPE, 0, 0, 0, 0, 0, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8, 9))
        assertNull(host(Msg.CURSOR_SHAPE, 2, 0, 0, 0, 0, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8))
        // Hotspot must lie inside the image.
        assertNull(host(Msg.CURSOR_SHAPE, 0, 0, 2, 0, 0, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8))
        assertNull(host(Msg.CURSOR_SHAPE, 0, 0, 0, 0, 1, 0, 2, 0, 1, 1, 2, 3, 4, 5, 6, 7, 8))
        assertNull(host(Msg.CURSOR_SHAPE, 1, 0, 0, 0, 0, 0, 0, 0, 1, 0x89))
        assertNull(host(Msg.CURSOR_SHAPE, 1, 0, 0, 0, 0, 0x01, 0x01, 0, 1, 0x89))
        assertNull(host(Msg.CURSOR_SHAPE, 1, 0, 0, 0, 0, 0, 1, 0, 1))
    }
}
