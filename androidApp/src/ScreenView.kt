package dev.mote.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import dev.mote.protocol.Codec

private const val MAX_FAILURES = 3
private const val FAILURE_WINDOW_MILLIS = 5000L

/**
 * Draws host video letterboxed and turns pointer and on-screen keyboard input into host messages. JPEG goes to one
 * SurfaceView by canvas and H.264 or HEVC to a sibling by MediaCodec, since a Surface a canvas has drawn to cannot be
 * handed to a codec; only the one for the host's codec is visible. The cursor view sits above both.
 */
class ScreenView(context: Context) : FrameLayout(context) {
    var session: Session? = null
    private val link get() = session?.link
    private val lock = Any()
    private val jpegView = SurfaceView(context)
    private val videoView = SurfaceView(context)
    val cursor = CursorView(context, this)

    // Guarded by lock: the canvas surface and its latest frame, the picture's place in this view, the codec chosen and its decoder.
    private var ready = false
    private var current: Bitmap? = null
    private val picture = RectF()
    private var mode = Codec.JPEG
    private var videoSurface: Surface? = null
    private var decoder: VideoDecoder? = null

    // UI thread only.
    private var videoWidth = 0
    private var videoHeight = 0
    private val failures = ArrayDeque<Long>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var button = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        videoView.visibility = View.GONE
        addView(jpegView)
        addView(videoView)
        addView(cursor)
        jpegView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = synchronized(lock) { ready = true }

            // Hosts send a frame only when the screen changes, so a resized panel redraws the one it has.
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = synchronized(lock) { render() }

            override fun surfaceDestroyed(holder: SurfaceHolder) = synchronized(lock) { ready = false }
        })
        videoView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                synchronized(lock) { videoSurface = holder.surface }
                startDecoder()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                val stopped = synchronized(lock) {
                    videoSurface = null
                    takeDecoder()
                }
                stopped?.release()
            }
        })
    }

    /** The video sink for one connection; the host's accepted codec decides which surface shows. */
    fun newSink(): VideoSink = Sink()

    /** Copies where the picture sits in this view into [out], and says whether there is one. */
    fun copyPicture(out: RectF): Boolean = synchronized(lock) {
        out.set(picture)
        !picture.isEmpty
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), getDefaultSize(0, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        place(jpegView, 0, 0, w, h)
        place(cursor, 0, 0, w, h)
        var l = 0
        var t = 0
        var r = w
        var b = h
        val sized = videoWidth > 0 && videoHeight > 0
        if (sized) {
            val scale = minOf(w.toFloat() / videoWidth, h.toFloat() / videoHeight)
            val pw = (videoWidth * scale).toInt()
            val ph = (videoHeight * scale).toInt()
            l = (w - pw) / 2
            t = (h - ph) / 2
            r = l + pw
            b = t + ph
        }
        place(videoView, l, t, r, b)
        synchronized(lock) {
            if (mode != Codec.JPEG) if (sized) picture.set(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()) else picture.setEmpty()
        }
        cursor.invalidate()
    }

    private fun place(child: View, l: Int, t: Int, r: Int, b: Int) {
        child.measure(View.MeasureSpec.makeMeasureSpec(r - l, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(b - t, View.MeasureSpec.EXACTLY))
        child.layout(l, t, r, b)
    }

    // The host chose [codec]: show its surface and start its decoder, which asks for a keyframe to begin on.
    private fun applyMode(codec: Int) {
        val old = synchronized(lock) {
            mode = codec
            picture.setEmpty()
            takeDecoder()
        }
        old?.release()
        failures.clear()
        videoWidth = 0
        videoHeight = 0
        jpegView.visibility = if (codec == Codec.JPEG) View.VISIBLE else View.GONE
        videoView.visibility = if (codec == Codec.JPEG) View.GONE else View.VISIBLE
        requestLayout()
        startDecoder()
    }

    // Builds the decoder outside the lock, since creating a codec is slow, and keeps it only if its surface and codec still stand.
    private fun startDecoder() {
        val codec: Int
        val surface: Surface
        synchronized(lock) {
            if (mode == Codec.JPEG || decoder != null) return
            codec = mode
            surface = videoSurface?.takeIf { it.isValid } ?: return
        }
        val made = try {
            VideoDecoder(DeviceCodecs.mime(codec), surface, ::onVideoSize, ::onDecoderError)
        } catch (_: Exception) {
            link?.close()
            return
        }
        val kept = synchronized(lock) {
            (mode == codec && videoSurface === surface && decoder == null).also { if (it) decoder = made }
        }
        if (!kept) {
            made.release()
            return
        }
        // The host's first keyframe may have come before there was a decoder to take it.
        link?.requestKeyframe()
    }

    private fun takeDecoder(): VideoDecoder? = decoder.also { decoder = null }

    private fun onVideoSize(source: VideoDecoder, width: Int, height: Int) {
        post {
            if (synchronized(lock) { decoder } !== source) return@post
            videoWidth = width
            videoHeight = height
            requestLayout()
        }
    }

    // A decoder that keeps failing right after a restart would loop on the same bad stream, so the connection ends instead.
    private fun onDecoderError(failed: VideoDecoder) {
        post {
            val stale = synchronized(lock) { if (decoder === failed) takeDecoder() else null }
            failed.release()
            if (stale == null) return@post
            val now = SystemClock.elapsedRealtime()
            failures.addLast(now)
            while (failures.first() < now - FAILURE_WINDOW_MILLIS) failures.removeFirst()
            if (failures.size >= MAX_FAILURES) link?.close() else startDecoder()
        }
    }

    /** Shows [bitmap] and returns the frame it replaces, which the reader thread may decode into again. */
    fun show(bitmap: Bitmap): Bitmap? = synchronized(lock) {
        val previous = current.takeIf { it !== bitmap }
        current = bitmap
        render()
        previous
    }

    private fun render() {
        val bitmap = current
        if (ready && mode == Codec.JPEG && bitmap != null) {
            val canvas = jpegView.holder.lockHardwareCanvas() ?: return
            try {
                val scale = minOf(canvas.width.toFloat() / bitmap.width, canvas.height.toFloat() / bitmap.height)
                val w = bitmap.width * scale
                val h = bitmap.height * scale
                val left = (canvas.width - w) / 2
                val top = (canvas.height - h) / 2
                val moved = picture.left != left || picture.top != top || picture.right != left + w || picture.bottom != top + h
                picture.set(left, top, left + w, top + h)
                canvas.drawColor(Color.BLACK)
                canvas.drawBitmap(bitmap, null, picture, paint)
                if (moved) cursor.postInvalidate()
            } finally {
                jpegView.holder.unlockCanvasAndPost(canvas)
            }
        }
    }

    private inner class Sink : VideoSink {
        private var codec = Codec.JPEG
        private val options = BitmapFactory.Options().apply { inMutable = true }

        override fun open(codec: Int) {
            this.codec = codec
            post { applyMode(codec) }
        }

        override fun frame(keyframe: Boolean, ptsMicros: Long, buffer: ByteArray, offset: Int, length: Int) {
            if (codec != Codec.JPEG) {
                synchronized(lock) { decoder }?.queue(keyframe, ptsMicros, buffer, offset, length)
                return
            }
            // The view keeps each frame for redraws and hands back the one before it to decode into.
            val bitmap = try {
                BitmapFactory.decodeByteArray(buffer, offset, length, options)
            } catch (_: IllegalArgumentException) {
                options.inBitmap = null
                BitmapFactory.decodeByteArray(buffer, offset, length, options)
            }
            if (bitmap != null) options.inBitmap = show(bitmap)
        }
    }

    override fun onCheckIsTextEditor() = true

    /** The on-screen keyboard: committed text goes to the host as text, Enter and Delete as keys. */
    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing = ""

            // The host has already typed [composing]; retype only what differs from it.
            private fun replace(text: String, keep: Boolean): Boolean {
                val same = composing.commonPrefixWith(text).length
                backspace(composing.codePointCount(same, composing.length))
                link?.text(text.substring(same))
                composing = if (keep) text else ""
                return true
            }

            override fun commitText(text: CharSequence, newCursorPosition: Int) = replace(text.toString(), false)

            override fun setComposingText(text: CharSequence, newCursorPosition: Int) = replace(text.toString(), true)

            override fun finishComposingText(): Boolean {
                composing = ""
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                backspace(beforeLength)
                return true
            }
        }
    }

    private fun backspace(count: Int) = repeat(count) {
        link?.key(true, KeyEvent.KEYCODE_DEL)
        link?.key(false, KeyEvent.KEYCODE_DEL)
    }

    private fun send(action: Int, e: MotionEvent) {
        val x: Float
        val y: Float
        synchronized(lock) {
            if (picture.isEmpty) return
            x = ((e.x - picture.left) / picture.width()).coerceIn(0f, 1f)
            y = ((e.y - picture.top) / picture.height()).coerceIn(0f, 1f)
        }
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
