package dev.mote.client

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import dev.mote.protocol.CursorFormat
import dev.mote.protocol.HostMessage

/** Draws the host's cursor over the picture from the cursor channel; it never takes touches. */
class CursorView(context: Context, private val screen: ScreenView) : View(context) {
    private var bitmap: Bitmap? = null
    private var hotX = 0
    private var hotY = 0
    private var x = 0f
    private var y = 0f
    private var visible = false
    private var displayWidth = 0
    private val picture = RectF()

    init {
        isClickable = false
        isFocusable = false
    }

    fun setShape(shape: HostMessage.CursorShape?) {
        bitmap = shape?.let(::decode)
        hotX = shape?.hotX ?: 0
        hotY = shape?.hotY ?: 0
        invalidate()
    }

    fun setPosition(position: HostMessage.CursorPos?) {
        x = position?.x ?: 0f
        y = position?.y ?: 0f
        visible = position?.visible == true
        invalidate()
    }

    /** The pixel width of the displayed host display, so the cursor keeps its size relative to the picture. */
    fun setDisplayWidth(width: Int) {
        displayWidth = width
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val image = bitmap ?: return
        if (!visible || x !in 0f..1f || y !in 0f..1f || !screen.copyPicture(picture)) return
        val scale = if (displayWidth > 0) picture.width() / displayWidth else 1f
        canvas.save()
        canvas.translate(picture.left + x * picture.width(), picture.top + y * picture.height())
        canvas.scale(scale, scale)
        canvas.drawBitmap(image, -hotX.toFloat(), -hotY.toFloat(), null)
        canvas.restore()
    }

    private fun decode(shape: HostMessage.CursorShape): Bitmap? =
        if (shape.format == CursorFormat.PNG) {
            BitmapFactory.decodeByteArray(shape.data, 0, shape.data.size)
        } else {
            // RGBA with straight alpha; createBitmap premultiplies packed ARGB ints.
            val pixels = IntArray(shape.width * shape.height) {
                val at = it * 4
                val d = shape.data
                ((d[at + 3].toInt() and 0xFF) shl 24) or ((d[at].toInt() and 0xFF) shl 16) or
                    ((d[at + 1].toInt() and 0xFF) shl 8) or (d[at + 2].toInt() and 0xFF)
            }
            Bitmap.createBitmap(pixels, shape.width, shape.height, Bitmap.Config.ARGB_8888)
        }
}
