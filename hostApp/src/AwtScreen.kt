package dev.mote.host

import dev.mote.server.CaptureRequest
import dev.mote.server.EncodedFrame
import dev.mote.server.ScreenSource
import java.awt.Color
import java.awt.MouseInfo
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val JPEG_QUALITY = 0.7f
private val ARROW_X = intArrayOf(0, 0, 4, 7, 9, 6, 11)
private val ARROW_Y = intArrayOf(0, 16, 12, 18, 17, 11, 11)

/** Captures with [Robot] at most [maxFps] times a second and emits a JPEG only when the picture or the pointer changed. */
class AwtScreen(private val displays: AwtDisplays, private val maxFps: Int = 30) : ScreenSource {
    override val codecs: List<Int> = emptyList()

    override fun frames(request: CaptureRequest): Flow<EncodedFrame> = flow {
        val robot = Robot()
        val interval = 1000L / maxFps
        var previous: IntArray? = null
        var previousPointer: Point? = null
        while (true) {
            val begun = System.nanoTime()
            val bounds = displays.bounds(request.displayId) ?: error("display ${request.displayId} is gone")
            val image = robot.createScreenCapture(bounds)
            val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            val pointer = if (request.drawCursor) MouseInfo.getPointerInfo()?.location else null
            if (previous == null || !pixels.contentEquals(previous) || pointer != previousPointer) {
                previous = pixels
                previousPointer = pointer
                if (pointer != null) drawPointer(image, pointer.x - bounds.x, pointer.y - bounds.y)
                emit(EncodedFrame(true, begun / 1000, jpeg(fit(image, request))))
            }
            delay(maxOf(0L, interval - (System.nanoTime() - begun) / 1_000_000))
        }
    }.flowOn(Dispatchers.IO)

    /** Only jpeg is offered, and every jpeg frame is a keyframe. */
    override fun requestKeyframe(request: CaptureRequest) = Unit

    private fun drawPointer(image: BufferedImage, x: Int, y: Int) {
        if (x < 0 || y < 0 || x >= image.width || y >= image.height) return
        val g = image.createGraphics()
        try {
            g.translate(x, y)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color.WHITE
            g.fillPolygon(ARROW_X, ARROW_Y, ARROW_X.size)
            g.color = Color.BLACK
            g.drawPolygon(ARROW_X, ARROW_Y, ARROW_X.size)
        } finally {
            g.dispose()
        }
    }

    /** Shrinks [image] to fit inside the request's limits, keeping the aspect ratio; never enlarges. */
    private fun fit(image: BufferedImage, request: CaptureRequest): BufferedImage {
        var scale = 1.0
        if (request.maxWidth > 0) scale = min(scale, request.maxWidth.toDouble() / image.width)
        if (request.maxHeight > 0) scale = min(scale, request.maxHeight.toDouble() / image.height)
        if (scale >= 1.0) return image
        val width = maxOf(1, (image.width * scale).roundToInt())
        val height = maxOf(1, (image.height * scale).roundToInt())
        val scaled = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = scaled.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(image, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return scaled
    }

    private fun jpeg(image: BufferedImage): ByteArray {
        val rgb = if (image.type == BufferedImage.TYPE_INT_RGB) image else redraw(image)
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val params = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = JPEG_QUALITY
        }
        val out = ByteArrayOutputStream()
        try {
            ImageIO.createImageOutputStream(out).use { stream ->
                writer.output = stream
                writer.write(null, IIOImage(rgb, null, null), params)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }

    private fun redraw(image: BufferedImage): BufferedImage {
        val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        try {
            g.drawImage(image, 0, 0, null)
        } finally {
            g.dispose()
        }
        return rgb
    }
}
