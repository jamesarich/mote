package dev.xrdesk.client

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

private const val DEFAULT_PORT = 7878
private const val MSG_HELLO = 1
private const val MSG_POINTER = 2
private const val MSG_SCROLL = 3
private const val MSG_KEY = 4
private const val MSG_FRAME = 16
private const val MSG_OK = 17
private const val MSG_DENIED = 18
private const val MAX_FRAME_BYTES = 16 shl 20

/** One connection to the host: a reader thread that decodes frames and a writer thread for input. */
class Link(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val onFrame: (Bitmap) -> Unit,
    private val onConnected: () -> Unit,
    private val onClosed: (String) -> Unit,
) {
    private val socket = Socket()
    private val outbox = LinkedBlockingQueue<ByteArray>()

    @Volatile private var closed = false

    fun start() {
        thread(name = "xrdesk-read") {
            var reason = "Disconnected"
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), 5000)
                thread(name = "xrdesk-write") { write() }
                send(MSG_HELLO, pin.toByteArray())
                reason = read()
            } catch (e: Exception) {
                if (!closed) reason = e.message ?: e.javaClass.simpleName
            } finally {
                close()
                onClosed(reason)
            }
        }
    }

    private fun read(): String {
        val input = DataInputStream(socket.getInputStream().buffered(1 shl 16))
        val options = BitmapFactory.Options().apply { inMutable = true }
        var buffer = ByteArray(1 shl 18)
        while (true) {
            val type = input.readUnsignedByte()
            val length = input.readInt()
            if (length < 0 || length > MAX_FRAME_BYTES) return "Bad frame from host"
            if (buffer.size < length) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            when (type) {
                MSG_OK -> onConnected()
                MSG_DENIED -> return "Wrong PIN"
                MSG_FRAME -> {
                    val bitmap = try {
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    } catch (_: IllegalArgumentException) {
                        options.inBitmap = null
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    } ?: continue
                    options.inBitmap = bitmap
                    onFrame(bitmap)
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

    fun send(type: Int, payload: ByteArray) {
        if (closed) return
        outbox.put(ByteBuffer.allocate(5 + payload.size).put(type.toByte()).putInt(payload.size).put(payload).array())
    }

    fun pointer(action: Int, button: Int, x: Float, y: Float) =
        send(MSG_POINTER, ByteBuffer.allocate(10).put(action.toByte()).put(button.toByte()).putFloat(x).putFloat(y).array())

    fun scroll(dx: Float, dy: Float) = send(MSG_SCROLL, ByteBuffer.allocate(8).putFloat(dx).putFloat(dy).array())

    fun key(down: Boolean, keyCode: Int) =
        send(MSG_KEY, ByteBuffer.allocate(5).put(if (down) 1 else 0).putInt(keyCode).array())

    fun close() {
        closed = true
        outbox.offer(ByteArray(0))
        runCatching { socket.close() }
    }
}

/** Draws host frames letterboxed and turns pointer input over the picture into host coordinates. */
class ScreenView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    var link: Link? = null
    private val lock = Any()
    private var ready = false
    private val picture = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var button = 0

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) = synchronized(lock) { ready = true }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = synchronized(lock) { ready = false }

    /** Called on the reader thread, which owns [bitmap] until its next decode. */
    fun draw(bitmap: Bitmap): Unit = synchronized(lock) {
        if (!ready) return
        val canvas = holder.lockHardwareCanvas() ?: return
        try {
            val scale = minOf(canvas.width.toFloat() / bitmap.width, canvas.height.toFloat() / bitmap.height)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            val left = (canvas.width - w) / 2
            val top = (canvas.height - h) / 2
            picture.set(left, top, left + w, top + h)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bitmap, null, picture, paint)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    private fun send(action: Int, e: MotionEvent) {
        val r = picture
        if (r.isEmpty) return
        val x = ((e.x - r.left) / r.width()).coerceIn(0f, 1f)
        val y = ((e.y - r.top) / r.height()).coerceIn(0f, 1f)
        link?.pointer(action, button, x, y)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                val mouse = e.isFromSource(InputDevice.SOURCE_MOUSE)
                button = when {
                    mouse && e.buttonState and MotionEvent.BUTTON_SECONDARY != 0 -> 1
                    mouse && e.buttonState and MotionEvent.BUTTON_TERTIARY != 0 -> 2
                    else -> 0
                }
                send(0, e)
                send(1, e)
            }
            MotionEvent.ACTION_MOVE -> send(0, e)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                send(0, e)
                send(2, e)
            }
        }
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE -> send(0, e)
            MotionEvent.ACTION_SCROLL ->
                link?.scroll(e.getAxisValue(MotionEvent.AXIS_HSCROLL), e.getAxisValue(MotionEvent.AXIS_VSCROLL))
            else -> return super.onGenericMotionEvent(e)
        }
        return true
    }
}

class MainActivity : Activity() {
    private lateinit var screen: ScreenView
    private lateinit var form: View
    private lateinit var hostField: EditText
    private lateinit var pinField: EditText
    private lateinit var status: TextView
    private var link: Link? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = getPreferences(MODE_PRIVATE)
        // `adb shell am start -n dev.xrdesk.client/.MainActivity -e host <ip> -e pin <pin>` skips typing in the headset.
        intent.getStringExtra("host")?.let { prefs.edit().putString("host", it).apply() }
        intent.getStringExtra("pin")?.let { prefs.edit().putString("pin", it).apply() }

        screen = ScreenView(this)
        hostField = EditText(this).apply {
            hint = "Mac address, for example 192.168.1.20"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("host", ""))
        }
        pinField = EditText(this).apply {
            hint = "PIN from the XRDesk menu"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getString("pin", ""))
        }
        status = TextView(this)
        val connect = Button(this).apply {
            text = "Connect"
            setOnClickListener { connect() }
        }
        form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(hostField)
            addView(pinField)
            addView(connect)
            addView(status)
        }
        val formSize = FrameLayout.LayoutParams(
            (420 * resources.displayMetrics.density).toInt(),
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        )
        setContentView(FrameLayout(this).apply {
            addView(screen)
            addView(form, formSize)
        })
    }

    override fun onStart() {
        super.onStart()
        if (hostField.text.isNotBlank() && pinField.text.isNotBlank()) connect()
    }

    override fun onStop() {
        super.onStop()
        link?.close()
    }

    private fun connect() {
        val entered = hostField.text.toString().trim()
        val pin = pinField.text.toString().trim()
        if (entered.isEmpty() || pin.isEmpty()) return
        getPreferences(MODE_PRIVATE).edit().putString("host", entered).putString("pin", pin).apply()
        val host = entered.substringBefore(':')
        val port = entered.substringAfter(':', "").toIntOrNull() ?: DEFAULT_PORT
        link?.close()
        status.text = "Connecting to $host:$port"
        lateinit var mine: Link
        mine = Link(
            host, port, pin,
            onFrame = screen::draw,
            onConnected = {
                runOnUiThread {
                    if (link === mine) {
                        form.visibility = View.GONE
                        screen.requestFocus()
                    }
                }
            },
            onClosed = { reason ->
                runOnUiThread {
                    if (link === mine) {
                        link = null
                        screen.link = null
                        status.text = reason
                        form.visibility = View.VISIBLE
                    }
                }
            },
        )
        link = mine
        screen.link = mine
        mine.start()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val active = link
        val system = event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem
        if (active == null || form.visibility == View.VISIBLE || system) return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> active.key(true, event.keyCode)
            KeyEvent.ACTION_UP -> active.key(false, event.keyCode)
        }
        return true
    }
}
