package dev.mote.protocol

/** The wire format in PROTOCOL.md. Pure Kotlin, so clients and hosts on any target share it. */
public const val DEFAULT_PORT: Int = 7878

/** A host closes a connection that sends a payload over this many bytes. */
public const val MAX_CLIENT_PAYLOAD: Int = 65536

/** A client closes a connection that receives a payload over this many bytes. */
public const val MAX_HOST_PAYLOAD: Int = 16 * 1024 * 1024
public const val MAX_TEXT_BYTES: Int = 4096
public const val MAX_CLIP_TEXT_BYTES: Int = 1 shl 20
public const val MAX_CLIP_IMAGE_BYTES: Int = 8 shl 20
public const val MAX_CLIP_PIXELS: Long = 7680L * 4320L

/** The largest payload a host accepts for a message of [type]. */
public fun maxClientPayload(type: Int): Int = if (type == Msg.CLIP_SET) 1 + MAX_CLIP_IMAGE_BYTES else MAX_CLIENT_PAYLOAD
public const val MAX_PIN_BYTES: Int = 64
public const val MAX_CODECS: Int = 3
public const val MAX_DISPLAYS: Int = 255
public const val MAX_DISPLAY_NAME_BYTES: Int = 255
public const val MAX_CURSOR_SIDE: Int = 256
public const val HEADER_BYTES: Int = 5

public object Msg {
    public const val HELLO: Int = 1
    public const val POINTER: Int = 2
    public const val SCROLL: Int = 3
    public const val KEY: Int = 4
    public const val TEXT: Int = 5
    public const val CLIP_SET: Int = 6
    public const val CLIP_ENABLE: Int = 7
    public const val REQUEST_KEYFRAME: Int = 8
    public const val SELECT_DISPLAY: Int = 9
    public const val PING: Int = 10
    public const val FRAME: Int = 16
    public const val OK: Int = 17
    public const val DENIED: Int = 18
    public const val CLIP: Int = 19
    public const val DISPLAYS: Int = 20
    public const val CURSOR_POS: Int = 21
    public const val CURSOR_SHAPE: Int = 22
    public const val PONG: Int = 23
}

public object Pointer {
    public const val MOVE: Int = 0
    public const val DOWN: Int = 1
    public const val UP: Int = 2
    public const val LEFT: Int = 0
    public const val RIGHT: Int = 1
    public const val MIDDLE: Int = 2
}

public object Codec {
    public const val JPEG: Int = 0
    public const val H264: Int = 1
    public const val HEVC: Int = 2
}

public object HelloFlags {
    public const val WANT_CURSOR: Int = 1
}

public object OkFlags {
    public const val CURSOR_CHANNEL: Int = 1
}

public object FrameFlags {
    public const val KEYFRAME: Int = 1
}

public object CursorFormat {
    public const val RGBA: Int = 0
    public const val PNG: Int = 1
}

/** Builds whole messages, header included. */
public object Wire {
    public fun message(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(HEADER_BYTES + payload.size)
        out[0] = type.toByte()
        putInt(out, 1, payload.size)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /** The payload length a 5-byte header announces. */
    public fun payloadLength(header: ByteArray): Int = getInt(header, 1)

    /** [codecs] in preference order; [maxWidth] and [maxHeight] of 0 mean no limit. */
    public fun hello(
        pin: String,
        codecs: List<Int> = listOf(Codec.JPEG),
        wantCursor: Boolean = false,
        maxWidth: Int = 0,
        maxHeight: Int = 0,
    ): ByteArray {
        val pinBytes = pin.encodeToByteArray()
        val payload = ByteArray(6 + codecs.size + pinBytes.size)
        payload[0] = if (wantCursor) HelloFlags.WANT_CURSOR.toByte() else 0
        putU16(payload, 1, maxWidth)
        putU16(payload, 3, maxHeight)
        payload[5] = codecs.size.toByte()
        codecs.forEachIndexed { i, codec -> payload[6 + i] = codec.toByte() }
        pinBytes.copyInto(payload, 6 + codecs.size)
        return message(Msg.HELLO, payload)
    }

    /** [x] and [y] are 0..1 across the selected display. */
    public fun pointer(action: Int, button: Int, x: Float, y: Float): ByteArray {
        val payload = ByteArray(10)
        payload[0] = action.toByte()
        payload[1] = button.toByte()
        putInt(payload, 2, x.toRawBits())
        putInt(payload, 6, y.toRawBits())
        return message(Msg.POINTER, payload)
    }

    /** Wheel notches with Android's signs: positive [dy] scrolls up, positive [dx] right. */
    public fun scroll(dx: Float, dy: Float): ByteArray {
        val payload = ByteArray(8)
        putInt(payload, 0, dx.toRawBits())
        putInt(payload, 4, dy.toRawBits())
        return message(Msg.SCROLL, payload)
    }

    /** [keyCode] is an Android `KeyEvent` keycode; see [Keys]. */
    public fun key(down: Boolean, keyCode: Int): ByteArray {
        val payload = ByteArray(5)
        payload[0] = if (down) 1 else 0
        putInt(payload, 1, keyCode)
        return message(Msg.KEY, payload)
    }

    public fun text(text: String): ByteArray = message(Msg.TEXT, text.encodeToByteArray())

    public fun clipSet(content: ClipContent): ByteArray = message(Msg.CLIP_SET, clipPayload(content))

    public fun clipEnable(on: Boolean): ByteArray = message(Msg.CLIP_ENABLE, byteArrayOf(if (on) 1 else 0))

    public fun requestKeyframe(): ByteArray = message(Msg.REQUEST_KEYFRAME)

    public fun selectDisplay(id: Int): ByteArray {
        val payload = ByteArray(4)
        putInt(payload, 0, id)
        return message(Msg.SELECT_DISPLAY, payload)
    }

    public fun ok(codec: Int, cursorChannel: Boolean): ByteArray =
        message(Msg.OK, byteArrayOf(codec.toByte(), if (cursorChannel) OkFlags.CURSOR_CHANNEL.toByte() else 0))

    public fun denied(): ByteArray = message(Msg.DENIED)

    /** [data] is a JPEG, or an Annex-B access unit; [ptsMicros] is the capture time on the host's monotonic clock. */
    public fun frame(keyframe: Boolean, ptsMicros: Long, data: ByteArray): ByteArray {
        val payload = ByteArray(9 + data.size)
        payload[0] = if (keyframe) FrameFlags.KEYFRAME.toByte() else 0
        putLong(payload, 1, ptsMicros)
        data.copyInto(payload, 9)
        return message(Msg.FRAME, payload)
    }

    public fun clip(content: ClipContent): ByteArray = message(Msg.CLIP, clipPayload(content))

    private fun clipPayload(content: ClipContent): ByteArray {
        val payload = ByteArray(1 + content.data.size)
        payload[0] = content.kind.toByte()
        content.data.copyInto(payload, 1)
        return payload
    }

    public fun displays(selected: Int, displays: List<DisplayInfo>): ByteArray {
        val names = displays.map { it.name.encodeToByteArray() }
        val payload = ByteArray(5 + 10 * displays.size + names.sumOf { it.size })
        putInt(payload, 0, selected)
        payload[4] = displays.size.toByte()
        var at = 5
        displays.forEachIndexed { i, d ->
            putInt(payload, at, d.id)
            putU16(payload, at + 4, d.width)
            putU16(payload, at + 6, d.height)
            payload[at + 8] = if (d.primary) 1 else 0
            payload[at + 9] = names[i].size.toByte()
            names[i].copyInto(payload, at + 10)
            at += 10 + names[i].size
        }
        return message(Msg.DISPLAYS, payload)
    }

    /** [x] and [y] are 0..1 across the selected display. */
    public fun ping(sent: Long): ByteArray {
        val payload = ByteArray(8)
        putLong(payload, 0, sent)
        return message(Msg.PING, payload)
    }

    public fun pong(sent: Long, hostMicros: Long): ByteArray {
        val payload = ByteArray(16)
        putLong(payload, 0, sent)
        putLong(payload, 8, hostMicros)
        return message(Msg.PONG, payload)
    }

    public fun cursorPos(x: Float, y: Float, visible: Boolean): ByteArray {
        val payload = ByteArray(9)
        putInt(payload, 0, x.toRawBits())
        putInt(payload, 4, y.toRawBits())
        payload[8] = if (visible) 1 else 0
        return message(Msg.CURSOR_POS, payload)
    }

    /** [data] is RGBA (straight alpha, rows top to bottom) or a PNG per [format]; the hotspot is in image pixels. */
    public fun cursorShape(format: Int, hotX: Int, hotY: Int, width: Int, height: Int, data: ByteArray): ByteArray {
        val payload = ByteArray(9 + data.size)
        payload[0] = format.toByte()
        putU16(payload, 1, hotX)
        putU16(payload, 3, hotY)
        putU16(payload, 5, width)
        putU16(payload, 7, height)
        data.copyInto(payload, 9)
        return message(Msg.CURSOR_SHAPE, payload)
    }
}
