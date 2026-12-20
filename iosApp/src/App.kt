package dev.mote.client

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Dispatchers
import platform.UIKit.UIApplication

/** The host list, and one host's session at a time over it. */
@Composable
fun App() {
    val store = remember { Hosts(IosSettings("hosts")) }
    val toggles = remember { IosSettings("toggles") }
    val hosts = remember { mutableStateListOf<Host>().apply { addAll(store.load()) } }
    var openId by remember { mutableStateOf<String?>(null) }
    val found by remember { discoverHosts() }.collectAsState(emptyList())
    fun reload() {
        hosts.clear()
        hosts.addAll(store.load())
    }

    val open = openId?.let { id -> hosts.firstOrNull { it.id == id } }
    if (open == null) {
        MoteTheme {
            HostListScreen(
                hosts = hosts,
                found = found,
                onOpen = { openId = it.id },
                onSave = { host, index ->
                    store.put(host, index)
                    reload()
                },
                onRemove = { host ->
                    store.remove(host.id)
                    reload()
                },
            )
        }
    } else {
        MoteTheme(dark = true) {
            SessionScreen(
                open,
                toggles,
                onPaired = { hostId, fingerprint ->
                    store.paired(hostId, fingerprint)
                    reload()
                },
                onHostList = { openId = null },
            )
        }
    }
}

@Composable
private fun SessionScreen(host: Host, settings: Settings, onPaired: (String, String) -> Unit, onHostList: () -> Unit) {
    val sink = remember { JpegSink() }
    val session = remember {
        Session(
            settings = settings,
            clipboard = IosClipboard,
            uiContext = Dispatchers.Main,
            video = { sink },
            capabilities = Capabilities(wantCursor = true),
            onPaired = onPaired,
        )
    }
    var keyboardRequests by remember { mutableStateOf(0) }
    DisposableEffect(Unit) {
        UIApplication.sharedApplication.idleTimerDisabled = true
        onDispose {
            UIApplication.sharedApplication.idleTimerDisabled = false
            session.stop()
        }
    }
    // Reconnects when the host is edited: a corrected PIN or a new address.
    LaunchedEffect(host.address, host.code) { session.connect(host) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { session.focusChanged(focused) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        sink.picture.value?.let { Screen(it, session) }
        KeyboardBridge(session, keyboardRequests)
        SessionOverlay(
            host = host,
            session = session,
            onUsed = {},
            onKeyboard = { keyboardRequests++ },
            onReconnect = { session.connect(host) },
            onHostList = onHostList,
        )
    }
}
