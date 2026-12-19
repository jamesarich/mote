package dev.mote.client

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import dev.mote.resources.Res
import dev.mote.resources.mote_mark
import org.jetbrains.compose.resources.painterResource

private object AwtClipboard : LocalClipboard {
    override fun read(): String? = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()

    override fun write(label: String, text: String) {
        try {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        } catch (_: IllegalStateException) {
        }
    }
}

private fun session(settings: Settings, sink: JpegSink, onPaired: (String, String) -> Unit) = Session(
    settings = settings,
    clipboard = AwtClipboard,
    uiContext = Dispatchers.Swing,
    video = { sink },
    capabilities = Capabilities(wantCursor = true),
    onPaired = onPaired,
)

/** One host's desktop in its own window, like one panel per host on the headset. */
@Composable
fun SessionWindow(host: Host, settings: Settings, onPaired: (String, String) -> Unit, onClose: () -> Unit, onHostList: () -> Unit) {
    val sink = remember { JpegSink() }
    val session = remember { session(settings, sink, onPaired) }
    DisposableEffect(Unit) { onDispose { session.stop() } }
    // Reconnects when the host is edited: a corrected pairing code or a new address.
    LaunchedEffect(host.address, host.code) { session.connect(host) }

    Window(
        onCloseRequest = onClose,
        title = host.name,
        icon = painterResource(Res.drawable.mote_mark),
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
                sink.picture.value?.let { Screen(it, session) }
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
