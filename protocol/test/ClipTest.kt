package dev.mote.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** PROTOCOL.md, Clipboard. */
class ClipTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)
    private val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
    private val gif = "GIF89a!".encodeToByteArray()

    // A receiver must tell the kinds apart, or a JPEG would be placed as a PNG.
    @Test
    fun eachImageKindParsesAsItself() {
        assertEquals(HostMessage.Clip(ClipContent(ClipKind.PNG, png)), Decode.host(Msg.CLIP, bytes(1) + png))
        assertEquals(HostMessage.Clip(ClipContent(ClipKind.JPEG, jpeg)), Decode.host(Msg.CLIP, bytes(2) + jpeg))
        assertEquals(HostMessage.Clip(ClipContent(ClipKind.GIF, gif)), Decode.host(Msg.CLIP, bytes(3) + gif))
        assertEquals(ClientMessage.ClipSet(ClipContent(ClipKind.GIF, "GIF87a".encodeToByteArray())), Decode.client(Msg.CLIP_SET, bytes(3) + "GIF87a".encodeToByteArray()))
    }

    // An image must start with its own format's signature; anything else closes the connection.
    @Test
    fun anImageWithoutItsSignatureIsMalformed() {
        assertNull(Decode.client(Msg.CLIP_SET, bytes(1) + jpeg))
        assertNull(Decode.client(Msg.CLIP_SET, bytes(2) + png))
        assertNull(Decode.client(Msg.CLIP_SET, bytes(3) + "GIF90a".encodeToByteArray()))
        assertNull(Decode.client(Msg.CLIP_SET, bytes(1)))
        assertNull(Decode.client(Msg.CLIP_SET, bytes(1, 0x89, 0x50)))
    }

    @Test
    fun anUnknownKindOrMissingKindIsMalformed() {
        assertNull(Decode.client(Msg.CLIP_SET, bytes(4, 0x68)))
        assertNull(Decode.client(Msg.CLIP_SET, bytes()))
        assertNull(Decode.host(Msg.CLIP, bytes()))
    }

    // Text may be empty on the wire (a receiver ignores it) and is at most 1048576 bytes.
    @Test
    fun textIsLimitedToOneMebibyte() {
        assertEquals(ClientMessage.ClipSet(ClipContent.text("")), Decode.client(Msg.CLIP_SET, bytes(0)))
        assertTrue(ClipContent(ClipKind.TEXT, ByteArray(1048576) { 0x61 }).isValid)
        assertFalse(ClipContent(ClipKind.TEXT, ByteArray(1048577) { 0x61 }).isValid)
        assertNull(Decode.client(Msg.CLIP_SET, ByteArray(1048578) { if (it == 0) 0 else 0x61 }))
    }

    // An image is at most 8388608 bytes, so a clipSet payload is at most 8388609 and every other one 65536.
    @Test
    fun imagesAreLimitedToEightMebibytes() {
        fun sized(size: Int) = ClipContent(ClipKind.PNG, png.copyOf(size))
        assertTrue(sized(8388608).isValid)
        assertFalse(sized(8388609).isValid)
        assertEquals(8388609, maxClientPayload(Msg.CLIP_SET))
        assertEquals(65536, maxClientPayload(Msg.TEXT))
        assertEquals(65536, maxClientPayload(Msg.HELLO))
    }

    // A sender picks the kind from the file it holds.
    @Test
    fun anImageFileIsRecognizedByItsSignature() {
        assertEquals(ClipKind.PNG, ClipContent.image(png)?.kind)
        assertEquals(ClipKind.JPEG, ClipContent.image(jpeg)?.kind)
        assertEquals(ClipKind.GIF, ClipContent.image(gif)?.kind)
        assertNull(ClipContent.image("BM".encodeToByteArray()))
    }
}
