package dev.mote.client

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.mote.resources.Res
import dev.mote.resources.app_name
import dev.mote.resources.mote_mark
import java.util.prefs.Preferences
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** [Settings] in the user's Java preferences, under one node per [name]. */
class DesktopSettings(name: String) : Settings {
    private val node = Preferences.userRoot().node("dev/mote/client/$name")

    override fun getString(key: String): String? = node.get(key, null)

    override fun putString(key: String, value: String) {
        node.put(key, value)
        node.flush()
    }
}

/** `--host <address> --code <pairing code> [--name <name>]` saves a host and opens it, like the Android debug extras. */
private fun hostFromArgs(args: Array<String>, store: Hosts): Host? {
    fun value(flag: String) = args.indexOf(flag).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    return store.putByAddress(value("--name"), value("--host") ?: return null, value("--code").orEmpty())
}

fun main(args: Array<String>) {
    val store = Hosts(DesktopSettings("hosts"))
    val toggles = DesktopSettings("toggles")
    val first = hostFromArgs(args, store)
    application {
        val hosts = remember { mutableStateListOf<Host>().apply { addAll(store.load()) } }
        val open = remember { mutableStateListOf<String>().apply { first?.let { add(it.id) } } }
        var listFocus by remember { mutableStateOf(0) }
        val found by remember { discoverHosts() }.collectAsState(emptyList())
        fun reload() {
            hosts.clear()
            hosts.addAll(store.load())
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = stringResource(Res.string.app_name),
            icon = painterResource(Res.drawable.mote_mark),
            state = rememberWindowState(size = DpSize(520.dp, 640.dp)),
        ) {
            // A session that asks for the host list brings this window forward.
            LaunchedEffect(listFocus) { if (listFocus > 0) window.toFront() }
            MoteTheme {
                HostListScreen(
                    hosts = hosts,
                    found = found,
                    onOpen = { if (it.id !in open) open.add(it.id) },
                    onSave = { host, index ->
                        store.put(host, index)
                        reload()
                    },
                    onRemove = { host ->
                        store.remove(host.id)
                        open.remove(host.id)
                        reload()
                    },
                )
            }
        }

        // One window per open host, like one panel per host on the headset.
        for (id in open) {
            val host = hosts.firstOrNull { it.id == id } ?: continue
            key(id) {
                SessionWindow(
                    host,
                    toggles,
                    onPaired = { hostId, fingerprint ->
                        store.paired(hostId, fingerprint)
                        reload()
                    },
                    onClose = { open.remove(id) },
                    onHostList = { listFocus++ },
                )
            }
        }
    }
}
