package dev.mote.client

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.Volatile

/** Where a session is in its connection. */
sealed interface Phase {
    data object Connecting : Phase

    data object Connected : Phase

    data class Failed(val why: Failure) : Phase
}

/** The clipboard of the device the client runs on. */
interface LocalClipboard {
    /** The text on it, or null when there is none or it cannot be read now. */
    fun read(): String?

    fun write(label: String, text: String)
}

/**
 * One host's session: its connection, its toggles and its clipboard sync. Each platform draws the JPEGs given
 * to the sink [frames] makes for each connection, feeds input to [link], and calls [connect], [stop], [focusChanged] and [key] from its UI thread.
 * [ui] runs a block on that thread.
 */
class Session(
    private val settings: Settings,
    private val clipboard: LocalClipboard,
    private val ui: (() -> Unit) -> Unit,
    private val frames: () -> (ByteArray, Int) -> Unit,
    private val onConnected: () -> Unit = {},
) {
    private val toggles = Toggles()
    var phase by mutableStateOf<Phase>(Phase.Connecting)
        private set
    var mouse by mutableStateOf(settings.getBoolean(MOUSE, true))
        private set
    var keys by mutableStateOf(settings.getBoolean(KEYS, true))
        private set
    var clipboardSync by mutableStateOf(settings.getBoolean(CLIPBOARD, true))
        private set
    @Volatile var link: Link? = null
        private set

    // The address and PIN a host refused. A try counts toward the host's lockout, so the same pair is not sent again.
    private var refused: Pair<String, String>? = null
    private var lastClip: String? = null
    private var focused = false

    init {
        toggles.mouse = mouse
        toggles.keys = keys
        toggles.clipboard = clipboardSync
    }

    /** Connects to [host], unless its PIN is the one the host just refused. */
    fun connect(host: Host) {
        stop()
        if (host.address to host.pin == refused) {
            phase = Phase.Failed(Failure.WrongPin)
            return
        }
        refused = null
        phase = Phase.Connecting
        val sink = frames()
        lateinit var mine: Link
        mine = Link(
            host.hostName, host.port, host.pin, toggles,
            // A connection that was replaced must not draw over its successor.
            onFrame = { buffer, length -> if (link === mine) sink(buffer, length) },
            onClipboard = { text ->
                ui {
                    if (link === mine && toggles.clipboard) {
                        lastClip = text
                        clipboard.write(host.name, text)
                    }
                }
            },
            onConnected = {
                ui {
                    if (link === mine) {
                        // The host's clipboard wins at connect; only later local copies go across.
                        if (focused) lastClip = clipboard.read()
                        phase = Phase.Connected
                        mine.clipboardEnable(toggles.clipboard)
                        onConnected()
                    }
                }
            },
            onClosed = { why ->
                ui {
                    if (link === mine) {
                        link = null
                        if (why == Failure.WrongPin) refused = host.address to host.pin
                        phase = Phase.Failed(why)
                    }
                }
            },
        )
        link = mine
        mine.start()
    }

    /** Closes the connection without reporting a failure. */
    fun stop() {
        link?.close()
        link = null
    }

    fun allowMouse(on: Boolean) {
        if (!on) link?.releaseMouse()
        mouse = on
        toggles.mouse = on
        settings.putBoolean(MOUSE, on)
    }

    fun allowKeys(on: Boolean) {
        if (!on) link?.releaseKeys()
        keys = on
        toggles.keys = on
        settings.putBoolean(KEYS, on)
    }

    fun syncClipboard(on: Boolean) {
        clipboardSync = on
        toggles.clipboard = on
        settings.putBoolean(CLIPBOARD, on)
        link?.clipboardEnable(on)
    }

    /**
     * This device to the host. Platforms may only read the clipboard while focused, so it runs on focus
     * and when the platform reports a change. A clipboard that arrived from one host reaches the others
     * this way, when their window takes focus.
     */
    fun pushClipboard() {
        val active = link ?: return
        if (phase != Phase.Connected || !toggles.clipboard || !focused) return
        val text = clipboard.read() ?: return
        if (text.isEmpty() || text == lastClip || text.encodeToByteArray().size > MAX_CLIP_BYTES) return
        lastClip = text
        active.clipboard(text)
    }

    fun focusChanged(hasFocus: Boolean) {
        focused = hasFocus
        if (hasFocus) {
            pushClipboard()
        } else {
            // The ups for anything still held would go to whichever window has focus next.
            link?.releaseKeys()
            link?.releaseMouse()
        }
    }

    /** Sends a key, given as an Android keycode, and says whether the host took it. */
    fun key(down: Boolean, keyCode: Int): Boolean {
        val active = link ?: return false
        if (phase != Phase.Connected || !toggles.keys) return false
        active.key(down, keyCode)
        return true
    }

    private companion object {
        const val MOUSE = "mouse"
        const val KEYS = "keys"
        const val CLIPBOARD = "clipboard"
    }
}
