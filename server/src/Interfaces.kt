package dev.mote.server

import dev.mote.protocol.ClipContent
import dev.mote.protocol.DisplayInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * What one capture produces: the display, the codec, the size limits of the clients it serves, and whether the cursor
 * is drawn into the video (false when those clients get the cursor channel instead).
 */
data class CaptureRequest(val displayId: Int, val codec: Int, val maxWidth: Int, val maxHeight: Int, val drawCursor: Boolean)

/** One picture in the codec of its [CaptureRequest]; [ptsMicros] is on the host's monotonic clock. */
class EncodedFrame(val keyframe: Boolean, val ptsMicros: Long, val data: ByteArray)

interface ScreenSource {
    /** Codecs this source can encode, in addition to the always available jpeg. */
    val codecs: List<Int>

    /**
     * Captures and encodes while collected. Emits a picture as soon as collection starts and then whenever the screen
     * changes; a failure or completion means capture stopped and the host closes its clients.
     */
    fun frames(request: CaptureRequest): Flow<EncodedFrame>

    /**
     * Makes the encoder of [request] emit a keyframe next, re-encoding the latest picture when the screen is unchanged.
     * May be called before [frames] is collected and repeatedly while a client waits. Only called for h264 and hevc.
     */
    fun requestKeyframe(request: CaptureRequest)
}

interface DisplayList {
    /** The current displays; the server uses the primary one first. */
    fun list(): List<DisplayInfo>
}

interface InputSink {
    /** [x] and [y] are 0..1 across the display [displayId]. */
    fun pointerMove(displayId: Int, x: Float, y: Float)

    /** [button] is a `Pointer` button id. */
    fun button(button: Int, down: Boolean)

    /** Whole wheel notches with Android's signs: positive [dy] scrolls up, positive [dx] right. */
    fun scroll(dx: Int, dy: Int)

    /** [keyCode] is an Android `KeyEvent` keycode; unmapped codes are ignored. */
    fun key(keyCode: Int, down: Boolean)

    /** Types [text] as is; a newline is the Return key. */
    fun text(text: String)
}

interface HostClipboard {
    /** The current content first, when there is some that may be sent, then each change. Collected only while a client wants the clipboard. */
    val content: Flow<ClipContent>

    fun write(content: ClipContent)
}

/** [rgba] is width x height x 4 bytes, straight alpha, rows top to bottom. */
class CursorImage(val hotX: Int, val hotY: Int, val width: Int, val height: Int, val rgba: ByteArray)

/** [x] and [y] are 0..1 across the display; they may fall outside it while the cursor is elsewhere. */
class CursorPosition(val x: Float, val y: Float, val visible: Boolean)

interface CursorSource {
    val shape: StateFlow<CursorImage?>

    fun positions(displayId: Int): Flow<CursorPosition>
}

class ServerConfig(
    val helloDeadlineMillis: Long = 5000,
    val deniedDelayMillis: Long = 1000,
    val maxAuthFailures: Int = 10,
)
