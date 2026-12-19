package dev.mote.client

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.mote.protocol.Msg
import dev.mote.protocol.Pointer
import dev.mote.protocol.Wire
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

const val MAX_CLIP_BYTES = 60_000
private const val MAX_TEXT_CHARS = 1000
private const val MAX_FRAME_BYTES = 16 shl 20

/** Why a connection ended. */
enum class Failure { WrongPin, Unreachable, Dropped, BadData }

/** What one session's toggles allow; read on the input paths and the reader thread. */
class Toggles {
    @Volatile var mouse = true

    @Volatile var keys = true

    @Volatile var clipboard = true
}

/** One connection to a host: a reader thread that decodes frames and a writer thread for input. See PROTOCOL.md. */
class Link(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val toggles: Toggles,
    private val onFrame: (Bitmap) -> Bitmap?,
    private val onClipboard: (String) -> Unit,
    private val onConnected: () -> Unit,
    private val onClosed: (Failure) -> Unit,
) {
    private val socket = Socket()
    private val outbox = LinkedBlockingQueue<ByteArray>()

    @Volatile private var closed = false
    private var accepted = false

    // What is down on the host, so it can be let go when a toggle or focus change would swallow the up. UI thread only.
    private val heldKeys = HashSet<Int>()
    private var heldButton = -1
    private var lastX = 0f
    private var lastY = 0f

    fun start() {
        thread(name = "mote-read") {
            var reason = Failure.Unreachable
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(host, port), 5000)
                thread(name = "mote-write") { write() }
                send(Wire.hello(pin))
                reason = read()
            } catch (_: Exception) {
                if (accepted) reason = Failure.Dropped
            } finally {
                close()
                onClosed(reason)
            }
        }
    }

    private fun read(): Failure {
        val input = DataInputStream(socket.getInputStream().buffered(1 shl 16))
        val options = BitmapFactory.Options().apply { inMutable = true }
        var buffer = ByteArray(1 shl 18)
        while (true) {
            val type = input.readUnsignedByte()
            val length = input.readInt()
            if (length < 0 || length > MAX_FRAME_BYTES) return Failure.BadData
            if (buffer.size < length) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            when (type) {
                Msg.OK -> {
                    accepted = true
                    onConnected()
                }
                Msg.DENIED -> return Failure.WrongPin
                Msg.CLIP -> onClipboard(String(buffer, 0, length))
                Msg.FRAME -> {
                    val bitmap = try {
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    } catch (_: IllegalArgumentException) {
                        options.inBitmap = null
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    } ?: continue
                    // The view keeps this frame for redraws and hands back the one before it to decode into.
                    options.inBitmap = onFrame(bitmap)
                }
            }
        }
    }

    private fun write() {
        try {
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            while (!closed) {
                out.write(outbox.take())
                if (outbox.isEmpty()) out.flush()
            }
        } catch (_: Exception) {
            close()
        }
    }

    private fun send(message: ByteArray) {
        if (!closed) outbox.put(message)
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
        closed = true
        outbox.offer(ByteArray(0))
        runCatching { socket.close() }
    }
}
