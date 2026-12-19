package dev.mote.client

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

const val DEFAULT_PORT = 7878
const val MAX_CLIP_BYTES = 60_000
private const val MSG_HELLO = 1
private const val MSG_POINTER = 2
private const val MSG_SCROLL = 3
private const val MSG_KEY = 4
private const val MSG_TEXT = 5
private const val MSG_CLIP_SET = 6
private const val MSG_CLIP_ENABLE = 7
private const val MSG_FRAME = 16
private const val MSG_OK = 17
private const val MSG_DENIED = 18
private const val MSG_CLIP = 19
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
                send(MSG_HELLO, pin.toByteArray())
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
                MSG_OK -> {
                    accepted = true
                    onConnected()
                }
                MSG_DENIED -> return Failure.WrongPin
                MSG_CLIP -> onClipboard(String(buffer, 0, length))
                MSG_FRAME -> {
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

    private fun send(type: Int, payload: ByteArray) {
        if (closed) return
        outbox.put(ByteBuffer.allocate(5 + payload.size).put(type.toByte()).putInt(payload.size).put(payload).array())
    }

    private fun sendPointer(action: Int, button: Int, x: Float, y: Float) =
        send(MSG_POINTER, ByteBuffer.allocate(10).put(action.toByte()).put(button.toByte()).putFloat(x).putFloat(y).array())

    private fun sendKey(down: Boolean, keyCode: Int) =
        send(MSG_KEY, ByteBuffer.allocate(5).put(if (down) 1 else 0).putInt(keyCode).array())

    fun pointer(action: Int, button: Int, x: Float, y: Float) {
        if (!toggles.mouse) return
        if (action == 1) heldButton = button else if (action == 2) heldButton = -1
        lastX = x
        lastY = y
        sendPointer(action, button, x, y)
    }

    fun releaseMouse() {
        if (heldButton >= 0) sendPointer(2, heldButton, lastX, lastY)
        heldButton = -1
    }

    fun releaseKeys() {
        heldKeys.forEach { sendKey(false, it) }
        heldKeys.clear()
    }

    fun scroll(dx: Float, dy: Float) {
        if (toggles.mouse) send(MSG_SCROLL, ByteBuffer.allocate(8).putFloat(dx).putFloat(dy).array())
    }

    fun key(down: Boolean, keyCode: Int) {
        if (!toggles.keys) return
        if (down) heldKeys.add(keyCode) else heldKeys.remove(keyCode)
        sendKey(down, keyCode)
    }

    fun text(text: String) {
        if (!toggles.keys || text.isEmpty()) return
        val cut = text.take(MAX_TEXT_CHARS)
        send(MSG_TEXT, (if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut).toByteArray())
    }

    fun clipboard(text: String) = send(MSG_CLIP_SET, text.toByteArray())

    fun clipboardEnable(on: Boolean) = send(MSG_CLIP_ENABLE, byteArrayOf(if (on) 1 else 0))

    fun close() {
        closed = true
        outbox.offer(ByteArray(0))
        runCatching { socket.close() }
    }
}
