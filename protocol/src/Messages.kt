package dev.mote.protocol

public data class DisplayInfo(val id: Int, val name: String, val width: Int, val height: Int, val primary: Boolean)

public sealed interface ClientMessage {
    public data class Hello(
        val pin: String,
        val codecs: List<Int>,
        val wantCursor: Boolean,
        val maxWidth: Int,
        val maxHeight: Int,
    ) : ClientMessage

    public data class PointerEvent(val action: Int, val button: Int, val x: Float, val y: Float) : ClientMessage

    public data class ScrollEvent(val dx: Float, val dy: Float) : ClientMessage

    public data class KeyEvent(val down: Boolean, val keyCode: Int) : ClientMessage

    public data class TextInput(val text: String) : ClientMessage

    public data class ClipSet(val content: ClipContent) : ClientMessage

    public data class ClipEnable(val on: Boolean) : ClientMessage

    public data object RequestKeyframe : ClientMessage

    public data class SelectDisplay(val id: Int) : ClientMessage

    public data class Ping(val sent: Long) : ClientMessage
}

public sealed interface HostMessage {
    public data class Ok(val codec: Int, val cursorChannel: Boolean) : HostMessage

    public data object Denied : HostMessage

    public class Frame(public val keyframe: Boolean, public val ptsMicros: Long, public val data: ByteArray) : HostMessage {
        override fun equals(other: Any?): Boolean =
            other is Frame && keyframe == other.keyframe && ptsMicros == other.ptsMicros && data.contentEquals(other.data)

        override fun hashCode(): Int = (keyframe.hashCode() * 31 + ptsMicros.hashCode()) * 31 + data.contentHashCode()
    }

    public data class Clip(val content: ClipContent) : HostMessage

    public data class Displays(val selected: Int, val displays: List<DisplayInfo>) : HostMessage

    public data class CursorPos(val x: Float, val y: Float, val visible: Boolean) : HostMessage

    public data class Pong(val sent: Long, val hostMicros: Long) : HostMessage

    public class CursorShape(
        public val format: Int,
        public val hotX: Int,
        public val hotY: Int,
        public val width: Int,
        public val height: Int,
        public val data: ByteArray,
    ) : HostMessage {
        override fun equals(other: Any?): Boolean =
            other is CursorShape && format == other.format && hotX == other.hotX && hotY == other.hotY &&
                width == other.width && height == other.height && data.contentEquals(other.data)

        override fun hashCode(): Int = (((format * 31 + hotX) * 31 + hotY) * 31 + width) * 31 + height + data.contentHashCode()
    }
}
