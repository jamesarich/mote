package dev.mote.client

import dev.mote.protocol.HEADER_BYTES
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

const val MAX_CLIP_BYTES = 60_000
private const val MAX_TEXT_CHARS = 1000
private const val MAX_FRAME_BYTES = 16 shl 20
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
 * One connection to a host: one coroutine reads frames and another writes input. See PROTOCOL.md.
 * [onFrame] gets a JPEG as a buffer and its length, and must be done with the buffer when it returns.
 */
class Link(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val toggles: Toggles,
    private val onFrame: (ByteArray, Int) -> Unit,
    private val onClipboard: (String) -> Unit,
    private val onConnected: () -> Unit,
    private val onClosed: (Failure) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val outbox = Channel<ByteArray>(Channel.UNLIMITED)

    @Volatile private var accepted = false

    // What is down on the host, so it can be let go when a toggle or focus change would swallow the up. UI thread only.
    private val heldKeys = HashSet<Int>()
    private var heldButton = -1
    private var lastX = 0f
    private var lastY = 0f

    /** Connects and runs until the host or [close] ends it; [onClosed] is then called once. */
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
                        send(Wire.hello(pin))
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
                onClosed(reason)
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
            if (length < 0 || length > MAX_FRAME_BYTES) return Failure.BadData
            if (buffer.size < length) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            when (type) {
                Msg.OK -> {
                    accepted = true
                    onConnected()
                }
                Msg.DENIED -> return Failure.WrongPin
                Msg.CLIP -> onClipboard(buffer.decodeToString(0, length))
                Msg.FRAME -> onFrame(buffer, length)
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
        outbox.trySend(message)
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

    fun close() {
        outbox.close()
        scope.cancel()
    }
}
