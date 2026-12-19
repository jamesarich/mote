@file:OptIn(ExperimentalComposeUiApi::class)

package dev.mote.client

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import dev.mote.protocol.Pointer
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import org.jetbrains.skia.Image as SkiaImage

private object AwtClipboard : LocalClipboard {
    override fun read(): String? = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()

    override fun write(label: String, text: String) {
        runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
    }
}

private fun session(settings: Settings, frame: MutableState<ImageBitmap?>) = Session(
    settings = settings,
    clipboard = AwtClipboard,
    ui = { EventQueue.invokeLater(it) },
    frames = {
        { buffer, length ->
            val image = SkiaImage.makeFromEncoded(buffer.copyOf(length))
            frame.value = image.toComposeImageBitmap()
            image.close()
        }
    },
)

/** One host's desktop in its own window, like one panel per host on the headset. */
@Composable
fun SessionWindow(host: Host, settings: Settings, onClose: () -> Unit, onHostList: () -> Unit) {
    val frame = remember { mutableStateOf<ImageBitmap?>(null) }
    val session = remember { session(settings, frame) }
    DisposableEffect(Unit) { onDispose { session.stop() } }
    // Reconnects when the host is edited: a corrected PIN or a new address.
    LaunchedEffect(host.address, host.pin) { session.connect(host) }

    Window(
        onCloseRequest = onClose,
        title = host.name,
        state = rememberWindowState(size = DpSize(1280.dp, 800.dp)),
        onPreviewKeyEvent = { event ->
            val down = when (event.type) {
                KeyEventType.KeyDown -> true
                KeyEventType.KeyUp -> false
                else -> null
            }
            val code = androidKeyCode(event)
            down != null && code != null && session.key(down, code)
        },
    ) {
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused) { session.focusChanged(focused) }
        MoteTheme(dark = true) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                frame.value?.let { Screen(it, session) }
                SessionOverlay(
                    host = host,
                    session = session,
                    onUsed = {},
                    onKeyboard = null,
                    onReconnect = { session.connect(host) },
                    onHostList = onHostList,
                )
            }
        }
    }
}

/** The host's picture, letterboxed, with pointer input mapped onto it. */
@Composable
private fun Screen(frame: ImageBitmap, session: Session) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var button by remember { mutableStateOf(Pointer.LEFT) }
    // The pointer handlers outlive a frame, and a later frame may be another size.
    val latest by rememberUpdatedState(frame)

    fun send(action: Int, event: PointerEvent) {
        val at = event.changes.firstOrNull()?.position ?: return
        val (x, y) = normalize(at, size, latest) ?: return
        session.link?.pointer(action, button, x, y)
    }
    Image(
        bitmap = frame,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .onPointerEvent(PointerEventType.Move) { send(Pointer.MOVE, it) }
            .onPointerEvent(PointerEventType.Press) {
                button = when (it.button) {
                    PointerButton.Secondary -> Pointer.RIGHT
                    PointerButton.Tertiary -> Pointer.MIDDLE
                    else -> Pointer.LEFT
                }
                send(Pointer.MOVE, it)
                send(Pointer.DOWN, it)
            }
            .onPointerEvent(PointerEventType.Release) {
                send(Pointer.MOVE, it)
                send(Pointer.UP, it)
            }
            .onPointerEvent(PointerEventType.Scroll) {
                // Compose scrolls down and right as positive; the wire uses Android's signs, where up is positive.
                val delta = it.changes.firstOrNull()?.scrollDelta ?: return@onPointerEvent
                session.link?.scroll(delta.x, -delta.y)
            },
    )
}

/** [at] as 0..1 across the picture, which is scaled to fit [size] and centered. */
private fun normalize(at: Offset, size: IntSize, frame: ImageBitmap): Pair<Float, Float>? {
    if (size.width == 0 || size.height == 0) return null
    val scale = minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height)
    val width = frame.width * scale
    val height = frame.height * scale
    val x = (at.x - (size.width - width) / 2) / width
    val y = (at.y - (size.height - height) / 2) / height
    return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
}
