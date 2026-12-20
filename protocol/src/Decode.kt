package dev.mote.protocol

/** Parses payloads into messages. Every function returns null for a payload that breaks PROTOCOL.md; [length] is the payload's size inside [payload]. */
public object Decode {
    public fun client(type: Int, payload: ByteArray, length: Int = payload.size): ClientMessage? = when (type) {
        Msg.HELLO -> hello(payload, length)
        Msg.POINTER -> pointer(payload, length)
        Msg.SCROLL -> scroll(payload, length)
        Msg.KEY -> key(payload, length)
        Msg.TEXT -> text(payload, length)?.let { ClientMessage.TextInput(it) }
        Msg.CLIP_SET -> clipContent(payload, length)?.let { ClientMessage.ClipSet(it) }
        Msg.CLIP_ENABLE -> flag(payload, length, 0, 1)?.let { ClientMessage.ClipEnable(it) }
        Msg.REQUEST_KEYFRAME -> if (length == 0) ClientMessage.RequestKeyframe else null
        Msg.SELECT_DISPLAY -> if (length == 4) ClientMessage.SelectDisplay(getInt(payload, 0)) else null
        Msg.PING -> if (length == 8) ClientMessage.Ping(getLong(payload, 0)) else null
        else -> null
    }

    public fun host(type: Int, payload: ByteArray, length: Int = payload.size): HostMessage? = when (type) {
        Msg.OK -> ok(payload, length)
        Msg.DENIED -> if (length == 0) HostMessage.Denied else null
        Msg.FRAME -> frame(payload, length)
        Msg.CLIP -> clipContent(payload, length)?.let { HostMessage.Clip(it) }
        Msg.DISPLAYS -> displays(payload, length)
        Msg.CURSOR_POS -> cursorPos(payload, length)
        Msg.CURSOR_SHAPE -> cursorShape(payload, length)
        Msg.PONG -> if (length == 16) HostMessage.Pong(getLong(payload, 0), getLong(payload, 8)) else null
        else -> null
    }

    private fun clipContent(payload: ByteArray, length: Int): ClipContent? {
        if (length < 1) return null
        val content = ClipContent(payload[0].toInt() and 0xFF, payload.copyOfRange(1, length))
        return if (content.isValid) content else null
    }

    private fun utf8(payload: ByteArray, from: Int, to: Int): String? =
        try {
            payload.decodeToString(from, to, throwOnInvalidSequence = true)
        } catch (_: Exception) {
            null
        }

    private fun flag(payload: ByteArray, length: Int, at: Int, expectedLength: Int): Boolean? {
        if (length != expectedLength) return null
        return when (getU8(payload, at)) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    private fun text(payload: ByteArray, length: Int): String? =
        if (length > MAX_TEXT_BYTES) null else utf8(payload, 0, length)

    private fun hello(payload: ByteArray, length: Int): ClientMessage.Hello? {
        if (length < 6) return null
        val flags = getU8(payload, 0)
        if (flags and HelloFlags.WANT_CURSOR.inv() != 0) return null
        val count = getU8(payload, 5)
        if (count > MAX_CODECS || length < 6 + count || length - 6 - count > MAX_PIN_BYTES) return null
        val codecs = List(count) { getU8(payload, 6 + it) }
        if (codecs.any { it != Codec.JPEG && it != Codec.H264 && it != Codec.HEVC }) return null
        val pin = utf8(payload, 6 + count, length) ?: return null
        return ClientMessage.Hello(
            pin = pin,
            codecs = codecs,
            wantCursor = flags and HelloFlags.WANT_CURSOR != 0,
            maxWidth = getU16(payload, 1),
            maxHeight = getU16(payload, 3),
        )
    }

    private fun pointer(payload: ByteArray, length: Int): ClientMessage.PointerEvent? {
        if (length != 10) return null
        val action = getU8(payload, 0)
        val button = getU8(payload, 1)
        if (action > Pointer.UP || button > Pointer.MIDDLE) return null
        return ClientMessage.PointerEvent(action, button, getFloat(payload, 2), getFloat(payload, 6))
    }

    private fun scroll(payload: ByteArray, length: Int): ClientMessage.ScrollEvent? =
        if (length == 8) ClientMessage.ScrollEvent(getFloat(payload, 0), getFloat(payload, 4)) else null

    private fun key(payload: ByteArray, length: Int): ClientMessage.KeyEvent? {
        if (length != 5) return null
        val down = when (getU8(payload, 0)) {
            0 -> false
            1 -> true
            else -> return null
        }
        return ClientMessage.KeyEvent(down, getInt(payload, 1))
    }

    private fun ok(payload: ByteArray, length: Int): HostMessage.Ok? {
        if (length != 2) return null
        val codec = getU8(payload, 0)
        val flags = getU8(payload, 1)
        if (codec != Codec.JPEG && codec != Codec.H264 && codec != Codec.HEVC) return null
        if (flags and OkFlags.CURSOR_CHANNEL.inv() != 0) return null
        return HostMessage.Ok(codec, flags and OkFlags.CURSOR_CHANNEL != 0)
    }

    private fun frame(payload: ByteArray, length: Int): HostMessage.Frame? {
        if (length < 9) return null
        val flags = getU8(payload, 0)
        if (flags and FrameFlags.KEYFRAME.inv() != 0) return null
        return HostMessage.Frame(
            keyframe = flags and FrameFlags.KEYFRAME != 0,
            ptsMicros = getLong(payload, 1),
            data = payload.copyOfRange(9, length),
        )
    }

    private fun displays(payload: ByteArray, length: Int): HostMessage.Displays? {
        if (length < 5) return null
        val count = getU8(payload, 4)
        var at = 5
        val list = ArrayList<DisplayInfo>(count)
        repeat(count) {
            if (at + 10 > length) return null
            val primary = when (getU8(payload, at + 8)) {
                0 -> false
                1 -> true
                else -> return null
            }
            val nameLength = getU8(payload, at + 9)
            if (at + 10 + nameLength > length) return null
            val name = utf8(payload, at + 10, at + 10 + nameLength) ?: return null
            list.add(DisplayInfo(getInt(payload, at), name, getU16(payload, at + 4), getU16(payload, at + 6), primary))
            at += 10 + nameLength
        }
        if (at != length) return null
        return HostMessage.Displays(getInt(payload, 0), list)
    }

    private fun cursorPos(payload: ByteArray, length: Int): HostMessage.CursorPos? {
        val visible = flag(payload, length, 8, 9) ?: return null
        return HostMessage.CursorPos(getFloat(payload, 0), getFloat(payload, 4), visible)
    }

    private fun cursorShape(payload: ByteArray, length: Int): HostMessage.CursorShape? {
        if (length < 10) return null
        val format = getU8(payload, 0)
        val hotX = getU16(payload, 1)
        val hotY = getU16(payload, 3)
        val width = getU16(payload, 5)
        val height = getU16(payload, 7)
        val size = length - 9
        if (width !in 1..MAX_CURSOR_SIDE || height !in 1..MAX_CURSOR_SIDE || hotX >= width || hotY >= height) return null
        when (format) {
            CursorFormat.RGBA -> if (size != width * height * 4) return null
            CursorFormat.PNG -> Unit
            else -> return null
        }
        return HostMessage.CursorShape(format, hotX, hotY, width, height, payload.copyOfRange(9, length))
    }
}
