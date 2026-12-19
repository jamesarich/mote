package dev.mote.client

import dev.mote.protocol.Codec
import dev.mote.protocol.Decode
import dev.mote.protocol.FrameFlags
import dev.mote.protocol.HEADER_BYTES
import dev.mote.protocol.HostMessage
import dev.mote.protocol.MAX_HOST_PAYLOAD
import dev.mote.protocol.Msg
import dev.mote.protocol.Pointer
import dev.mote.protocol.Wire
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

const val MAX_CLIP_BYTES = 60_000
private const val MAX_TEXT_CHARS = 1000
private const val FRAME_HEADER_BYTES = 9
private const val CONNECT_MILLIS = 5000L

/** Why a connection ended. */
enum class Failure { WrongPin, Unreachable, Dropped, BadData }

/** What one session's toggles allow; read on the input paths and the reader thread. */
class Toggles {
    @Volatile var mouse = true

    @Volatile var keys = true

    @Volatile var clipboard = true
}

/**
 * What this client tells the host in its hello. [codecs] are the [Codec] ids it can decode, most preferred first;
 * jpeg is always understood. A [maxWidth] and [maxHeight] of 0 mean no limit.
 */
class Capabilities(
    val codecs: List<Int> = emptyList(),
    val wantCursor: Boolean = false,
    val maxWidth: Int = 0,
    val maxHeight: Int = 0,
)

/** Receives a connection's video on its reader thread. A blocking sink slows the host's sending, which is how it drops frames. */
interface VideoSink {
    /** The host accepted and chose [codec]; no frame comes before this. */
    fun open(codec: Int) {}

    /** One picture in the chosen codec. [buffer] is reused, so the data must be consumed before this returns. */
    fun frame(keyframe: Boolean, ptsMicros: Long, buffer: ByteArray, offset: Int, length: Int)
}

/** Where a [Link] is. */
sealed interface LinkState {
    data object Connecting : LinkState

    data class Open(val codec: Int, val cursorChannel: Boolean) : LinkState

    data class Closed(val why: Failure) : LinkState
}

/**
 * One connection to a host: one coroutine reads messages and another writes input. See PROTOCOL.md.
 * The link owns its coroutines: [close] or the end of the connection cancels them, and [state] then ends in [LinkState.Closed].
 */
class Link(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val toggles: Toggles,
    private val capabilities: Capabilities,
    private val video: VideoSink,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val outbox = Channel<ByteArray>(Channel.UNLIMITED)
    private val clipChannel = Channel<String>(Channel.CONFLATED)
    private val mutableState = MutableStateFlow<LinkState>(LinkState.Connecting)
    private val mutableDisplays = MutableStateFlow<HostMessage.Displays?>(null)
    private val mutableCursorShape = MutableStateFlow<HostMessage.CursorShape?>(null)
    private val mutableCursorPosition = MutableStateFlow<HostMessage.CursorPos?>(null)

    val state: StateFlow<LinkState> = mutableState.asStateFlow()

    /** The host's clipboard each time it changes; only the newest is kept while nobody collects. */
    val clips: Flow<String> = clipChannel.receiveAsFlow()

    val displays: StateFlow<HostMessage.Displays?> = mutableDisplays.asStateFlow()
    val cursorShape: StateFlow<HostMessage.CursorShape?> = mutableCursorShape.asStateFlow()
    val cursorPosition: StateFlow<HostMessage.CursorPos?> = mutableCursorPosition.asStateFlow()

    @Volatile private var accepted = false

    // What is down on the host, so it can be let go when a toggle or focus change would swallow the up. UI thread only.
    private val heldKeys = HashSet<Int>()
    private var heldButton = -1
    private var lastX = 0f
    private var lastY = 0f

    /** Connects and runs until the host or [close] ends it; [state] then becomes [LinkState.Closed] once. */
    fun start() {
        scope.launch {
            var reason = Failure.Unreachable
            val selector = SelectorManager(Dispatchers.Default)
            try {
                val socket = withTimeout(CONNECT_MILLIS) {
                    aSocket(selector).tcp().connect(host, port) {
                        noDelay = true
                        keepAlive = true
                    }
                }
                try {
                    coroutineScope {
                        val writer = launch { write(socket.openWriteChannel(autoFlush = false)) }
                        send(Wire.hello(pin, capabilities.codecs, capabilities.wantCursor, capabilities.maxWidth, capabilities.maxHeight))
                        reason = read(socket.openReadChannel())
                        writer.cancel()
                    }
                } finally {
                    socket.close()
                }
            } catch (_: Throwable) {
                // A refused or timed-out connect, a dropped socket, or close().
                if (accepted) reason = Failure.Dropped
            } finally {
                selector.close()
                close()
                mutableState.value = LinkState.Closed(reason)
            }
        }
    }

    private suspend fun read(input: ByteReadChannel): Failure {
        val header = ByteArray(HEADER_BYTES)
        var buffer = ByteArray(1 shl 18)
        while (true) {
            input.readFully(header)
            val type = header[0].toInt() and 0xFF
            val length = Wire.payloadLength(header)
            if (length < 0 || length > MAX_HOST_PAYLOAD) return Failure.BadData
            if (buffer.size < length) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            if (type == Msg.FRAME) {
                if (!accepted || length < FRAME_HEADER_BYTES) return Failure.BadData
                val flags = buffer[0].toInt() and 0xFF
                if (flags and FrameFlags.KEYFRAME.inv() != 0) return Failure.BadData
                var pts = 0L
                for (i in 1..8) pts = (pts shl 8) or (buffer[i].toLong() and 0xFF)
                try {
                    video.frame(flags and FrameFlags.KEYFRAME != 0, pts, buffer, FRAME_HEADER_BYTES, length - FRAME_HEADER_BYTES)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return Failure.BadData
                }
                continue
            }
            val message = Decode.host(type, buffer, length) ?: return Failure.BadData
            if (message is HostMessage.Denied) return if (accepted) Failure.BadData else Failure.WrongPin
            if (message is HostMessage.Ok) {
                if (accepted || (message.codec != Codec.JPEG && message.codec !in capabilities.codecs)) return Failure.BadData
                if (message.cursorChannel && !capabilities.wantCursor) return Failure.BadData
                accepted = true
                video.open(message.codec)
                mutableState.value = LinkState.Open(message.codec, message.cursorChannel)
                continue
            }
            if (!accepted) return Failure.BadData
            val cursorChannel = (mutableState.value as? LinkState.Open)?.cursorChannel == true
            when (message) {
                is HostMessage.Clip -> {
                    val _ = clipChannel.trySend(message.text)
                }
                is HostMessage.Displays -> mutableDisplays.value = message
                is HostMessage.CursorShape -> if (cursorChannel) mutableCursorShape.value = message else return Failure.BadData
                is HostMessage.CursorPos -> if (cursorChannel) mutableCursorPosition.value = message else return Failure.BadData
                else -> return Failure.BadData
            }
        }
    }

    private suspend fun write(output: ByteWriteChannel) {
        for (first in outbox) {
            output.writeFully(first)
            // Whatever else is already waiting goes out in the same flush.
            while (true) output.writeFully(outbox.tryReceive().getOrNull() ?: break)
            output.flush()
        }
    }

    private fun send(message: ByteArray) {
        val _ = outbox.trySend(message)
    }

    fun pointer(action: Int, button: Int, x: Float, y: Float) {
        if (!toggles.mouse) return
        if (action == Pointer.DOWN) heldButton = button else if (action == Pointer.UP) heldButton = -1
        lastX = x
        lastY = y
        send(Wire.pointer(action, button, x, y))
    }

    fun releaseMouse() {
        if (heldButton >= 0) send(Wire.pointer(Pointer.UP, heldButton, lastX, lastY))
        heldButton = -1
    }

    fun releaseKeys() {
        heldKeys.forEach { send(Wire.key(false, it)) }
        heldKeys.clear()
    }

    fun scroll(dx: Float, dy: Float) {
        if (toggles.mouse) send(Wire.scroll(dx, dy))
    }

    fun key(down: Boolean, keyCode: Int) {
        if (!toggles.keys) return
        if (down) heldKeys.add(keyCode) else heldKeys.remove(keyCode)
        send(Wire.key(down, keyCode))
    }

    fun text(text: String) {
        if (!toggles.keys || text.isEmpty()) return
        val cut = text.take(MAX_TEXT_CHARS)
        send(Wire.text(if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut))
    }

    fun clipboard(text: String) = send(Wire.clipSet(text))

    fun clipboardEnable(on: Boolean) = send(Wire.clipEnable(on))

    /** Asks for a keyframe, which a decoder needs after an error or a new surface. */
    fun requestKeyframe() = send(Wire.requestKeyframe())

    /** Switches the video and the pointer to the host display with [id], one of [displays]. */
    fun selectDisplay(id: Int) = send(Wire.selectDisplay(id))

    fun close() {
        outbox.close()
        scope.cancel()
    }
}
