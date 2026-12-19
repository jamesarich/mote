package dev.mote.protocol

/** The wire format in PROTOCOL.md. Pure Kotlin, so clients and hosts on any target share it. */
const val DEFAULT_PORT = 7878

/** A host closes a connection that sends a payload over this many bytes. */
const val MAX_CLIENT_PAYLOAD = 65536
const val MAX_TEXT_BYTES = 4096
const val HEADER_BYTES = 5

object Msg {
    const val HELLO = 1
    const val POINTER = 2
    const val SCROLL = 3
    const val KEY = 4
    const val TEXT = 5
    const val CLIP_SET = 6
    const val CLIP_ENABLE = 7
    const val FRAME = 16
    const val OK = 17
    const val DENIED = 18
    const val CLIP = 19
}

object Pointer {
    const val MOVE = 0
    const val DOWN = 1
    const val UP = 2
    const val LEFT = 0
    const val RIGHT = 1
    const val MIDDLE = 2
}

/** Builds whole messages, header included. */
object Wire {
    fun message(type: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(HEADER_BYTES + payload.size)
        out[0] = type.toByte()
        putInt(out, 1, payload.size)
        payload.copyInto(out, HEADER_BYTES)
        return out
    }

    /** The payload length a 5-byte header announces. */
    fun payloadLength(header: ByteArray): Int = getInt(header, 1)

    fun hello(pin: String) = message(Msg.HELLO, pin.encodeToByteArray())

    /** [x] and [y] are 0..1 across the captured display. */
    fun pointer(action: Int, button: Int, x: Float, y: Float): ByteArray {
        val payload = ByteArray(10)
        payload[0] = action.toByte()
        payload[1] = button.toByte()
        putInt(payload, 2, x.toRawBits())
        putInt(payload, 6, y.toRawBits())
        return message(Msg.POINTER, payload)
    }

    /** Wheel notches with Android's signs: positive [dy] scrolls up, positive [dx] right. */
    fun scroll(dx: Float, dy: Float): ByteArray {
        val payload = ByteArray(8)
        putInt(payload, 0, dx.toRawBits())
        putInt(payload, 4, dy.toRawBits())
        return message(Msg.SCROLL, payload)
    }

    /** [keyCode] is an Android `KeyEvent` keycode; see [Keys]. */
    fun key(down: Boolean, keyCode: Int): ByteArray {
        val payload = ByteArray(5)
        payload[0] = if (down) 1 else 0
        putInt(payload, 1, keyCode)
        return message(Msg.KEY, payload)
    }

    fun text(text: String) = message(Msg.TEXT, text.encodeToByteArray())

    fun clipSet(text: String) = message(Msg.CLIP_SET, text.encodeToByteArray())

    fun clipEnable(on: Boolean) = message(Msg.CLIP_ENABLE, byteArrayOf(if (on) 1 else 0))

    private fun putInt(into: ByteArray, at: Int, value: Int) {
        into[at] = (value ushr 24).toByte()
        into[at + 1] = (value ushr 16).toByte()
        into[at + 2] = (value ushr 8).toByte()
        into[at + 3] = value.toByte()
    }

    private fun getInt(from: ByteArray, at: Int): Int =
        (from[at].toInt() and 0xFF shl 24) or
            (from[at + 1].toInt() and 0xFF shl 16) or
            (from[at + 2].toInt() and 0xFF shl 8) or
            (from[at + 3].toInt() and 0xFF)
}
