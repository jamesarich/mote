package dev.mote.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/** Draws host frames letterboxed and turns pointer and on-screen keyboard input into host messages. */
class ScreenView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    var session: Session? = null
    private val link get() = session?.link
    private val lock = Any()
    private var ready = false
    private val picture = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var button = 0
    private var current: Bitmap? = null

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) = synchronized(lock) { ready = true }

    // Hosts send a frame only when the screen changes, so a resized panel redraws the one it has.
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = synchronized(lock) { render() }

    override fun surfaceDestroyed(holder: SurfaceHolder) = synchronized(lock) { ready = false }

    /** Shows [bitmap] and returns the frame it replaces, which the reader thread may decode into again. */
    fun show(bitmap: Bitmap): Bitmap? = synchronized(lock) {
        val previous = current.takeIf { it !== bitmap }
        current = bitmap
        render()
        previous
    }

    private fun render() {
        val bitmap = current
        if (ready && bitmap != null) {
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
