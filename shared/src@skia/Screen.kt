@file:OptIn(ExperimentalComposeUiApi::class)

package dev.mote.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mote.protocol.CursorFormat
import dev.mote.protocol.HostMessage
import dev.mote.protocol.Pointer
import kotlin.math.roundToInt
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Image as SkiaImage

/** Decodes the host's JPEG frames, the only codec the Skia clients understand, into [picture]. */
class JpegSink : VideoSink {
    val picture = mutableStateOf<ImageBitmap?>(null)

    override fun frame(keyframe: Boolean, ptsMicros: Long, buffer: ByteArray, offset: Int, length: Int) {
        val image = SkiaImage.makeFromEncoded(buffer.copyOfRange(offset, offset + length))
        try {
            picture.value = image.toComposeImageBitmap()
        } finally {
            image.close()
        }
    }
}

/**
 * The host's picture, letterboxed, with the host's cursor drawn over it and pointer input mapped onto it. A mouse
 * button is that button; a touch is a left button, so a tap is a click and a drag is a drag.
 */
@Composable
fun Screen(picture: ImageBitmap, session: Session) {
    var box by remember { mutableStateOf(IntSize.Zero) }
    // The pointer handler outlives a frame, and a later frame may be another size.
    val latest by rememberUpdatedState(picture)

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(session) {
                awaitPointerEventScope {
                    var active: PointerId? = null
                    var button = Pointer.LEFT
                    fun send(action: Int, at: Offset) {
                        val rect = pictureRect(box, latest) ?: return
                        val x = ((at.x - rect.left) / rect.width).coerceIn(0f, 1f)
                        val y = ((at.y - rect.top) / rect.height).coerceIn(0f, 1f)
                        session.link?.pointer(action, button, x, y)
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val held = active
                        val changed = if (held == null) event.changes.firstOrNull() else event.changes.firstOrNull { it.id == held }
                        val change = changed ?: continue
                        when (event.type) {
                            PointerEventType.Move -> send(Pointer.MOVE, change.position)
                            PointerEventType.Press -> if (held == null) {
                                active = change.id
                                button = when (event.button) {
                                    PointerButton.Secondary -> Pointer.RIGHT
                                    PointerButton.Tertiary -> Pointer.MIDDLE
                                    else -> Pointer.LEFT
                                }
                                send(Pointer.MOVE, change.position)
                                send(Pointer.DOWN, change.position)
                            }
                            PointerEventType.Release -> if (held != null) {
                                send(Pointer.MOVE, change.position)
                                send(Pointer.UP, change.position)
                                active = null
                            }
                            // Compose scrolls down and right as positive; the wire uses Android's signs, where up is positive.
                            PointerEventType.Scroll -> session.link?.scroll(change.scrollDelta.x, -change.scrollDelta.y)
                        }
                    }
                }
            },
    ) {
        Image(bitmap = picture, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        HostCursor(session, box, picture)
    }
}

@Composable
private fun HostCursor(session: Session, box: IntSize, picture: ImageBitmap) {
    val shape by session.cursorShape.collectAsStateWithLifecycle()
    val position by session.cursorPosition.collectAsStateWithLifecycle()
    val displays by session.displays.collectAsStateWithLifecycle()
    val image = remember(shape) { shape?.let(::decodeCursor) }
    val at = position
    val rect = pictureRect(box, picture)
    val current = shape
    if (image == null || current == null || at == null || !at.visible || rect == null) return
    val hostWidth = displays?.let { list -> list.displays.firstOrNull { it.id == list.selected }?.width } ?: 0
    // The shape is in host pixels, so it scales with the picture.
    val scale = if (hostWidth > 0) rect.width / hostWidth else 1f
    Canvas(Modifier.fillMaxSize()) {
        drawImage(
            image = image,
            dstOffset = IntOffset(
                (rect.left + at.x * rect.width - current.hotX * scale).roundToInt(),
                (rect.top + at.y * rect.height - current.hotY * scale).roundToInt(),
            ),
            dstSize = IntSize((image.width * scale).roundToInt().coerceAtLeast(1), (image.height * scale).roundToInt().coerceAtLeast(1)),
        )
    }
}

private fun decodeCursor(shape: HostMessage.CursorShape): ImageBitmap? = runCatching {
    val image = if (shape.format == CursorFormat.PNG) {
        SkiaImage.makeFromEncoded(shape.data)
    } else {
        val info = ImageInfo(shape.width, shape.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        SkiaImage.makeRaster(info, shape.data, shape.width * 4)
    }
    image.toComposeImageBitmap().also { image.close() }
}.getOrNull()

/** Where [frame], scaled to fit [box] and centered, lies in it. */
private fun pictureRect(box: IntSize, frame: ImageBitmap): Rect? {
    if (box.width == 0 || box.height == 0) return null
    val scale = minOf(box.width.toFloat() / frame.width, box.height.toFloat() / frame.height)
    val width = frame.width * scale
    val height = frame.height * scale
    return Rect((box.width - width) / 2, (box.height - height) / 2, (box.width + width) / 2, (box.height + height) / 2)
}
