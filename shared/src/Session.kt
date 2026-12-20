package dev.mote.client

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mote.protocol.HostMessage
import dev.mote.protocol.ClipContent
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where a session is in its connection. */
sealed interface Phase {
    data object Connecting : Phase

    data object Connected : Phase

    data class Failed(val why: Failure) : Phase
}

/** The clipboard of the device the client runs on. */
interface LocalClipboard {
    /** What is on it as content, or null when there is nothing to send or it cannot be read now. Text wins over an image. May block. */
    fun read(): ClipContent?

    /** Places [content]; an image the device cannot place is ignored. May block. */
    fun write(label: String, content: ClipContent)
}

/**
 * One host's session: its connection, its toggles and its clipboard sync. Each platform draws the video given to the
 * sink [video] makes for each connection, feeds input to [link], and calls [connect], [stop], [focusChanged] and [key]
 * from its UI thread. State changes are collected on [uiContext], which must be that thread's dispatcher.
 */
class Session(
    private val settings: Settings,
    private val clipboard: LocalClipboard,
    uiContext: CoroutineContext,
    private val video: () -> VideoSink,
    private val capabilities: Capabilities = Capabilities(),
    private val onConnected: () -> Unit = {},
    private val onPaired: (hostId: String, fingerprint: String) -> Unit = { _, _ -> },
) {
    private val scope = CoroutineScope(SupervisorJob() + uiContext)
    private var collecting: Job? = null
    private val toggles = Toggles()
    var phase by mutableStateOf<Phase>(Phase.Connecting)
        private set
    var mouse by mutableStateOf(settings.getBoolean(MOUSE, true))
        private set
    var keys by mutableStateOf(settings.getBoolean(KEYS, true))
        private set
    var clipboardSync by mutableStateOf(settings.getBoolean(CLIPBOARD, true))
        private set
    var stats by mutableStateOf(settings.getBoolean(STATS, false))
        private set
    @Volatile var link: Link? = null
        private set

    private val mutableDisplays = MutableStateFlow<HostMessage.Displays?>(null)
    private val mutableCursorShape = MutableStateFlow<HostMessage.CursorShape?>(null)
    private val mutableCursorPosition = MutableStateFlow<HostMessage.CursorPos?>(null)

    /** The host's displays and which one is shown; null until the host lists them. */
    val displays: StateFlow<HostMessage.Displays?> = mutableDisplays.asStateFlow()
    val cursorShape: StateFlow<HostMessage.CursorShape?> = mutableCursorShape.asStateFlow()
    val cursorPosition: StateFlow<HostMessage.CursorPos?> = mutableCursorPosition.asStateFlow()

    // The address and pairing code a host refused. A try counts toward the host's lockout, so the same pair is not sent again.
    private var refused: Pair<String, String>? = null
    private var lastClip: ClipContent? = null
    private var reading: Job? = null
    private var focused = false

    init {
        toggles.mouse = mouse
        toggles.keys = keys
        toggles.clipboard = clipboardSync
    }

    /** Connects to [host], unless its pairing code is the one the host just refused. */
    fun connect(host: Host) {
        stop()
        if (host.address to host.code == refused) {
            phase = Phase.Failed(Failure.WrongPin)
            return
        }
        refused = null
        phase = Phase.Connecting
        mutableDisplays.value = null
        mutableCursorShape.value = null
        mutableCursorPosition.value = null
        val sink = video()
        lateinit var mine: Link
        // A connection that was replaced must not draw over its successor.
        val guarded = object : VideoSink {
            override fun open(codec: Int) {
                if (link === mine) sink.open(codec)
            }

            override fun frame(keyframe: Boolean, ptsMicros: Long, buffer: ByteArray, offset: Int, length: Int) {
                if (link === mine) sink.frame(keyframe, ptsMicros, buffer, offset, length)
            }
        }
        mine = Link(host.hostName, host.port, host.code, host.fingerprint, toggles, capabilities, guarded)
        link = mine
        collecting = scope.launch {
            launch {
                mine.clips.collect { content ->
                    if (toggles.clipboard && content.data.isNotEmpty()) {
                        lastClip = content
                        withContext(Dispatchers.Default) { clipboard.write(host.name, content) }
                    }
                }
            }
            launch { mine.displays.collect { mutableDisplays.value = it } }
            launch { mine.cursorShape.collect { mutableCursorShape.value = it } }
            launch { mine.cursorPosition.collect { mutableCursorPosition.value = it } }
            mine.state.collect { state ->
                when (state) {
                    LinkState.Connecting -> {}
                    is LinkState.Open -> {
                        // The host's clipboard wins at connect; only later local copies go across.
                        if (focused) lastClip = withContext(Dispatchers.Default) { clipboard.read() }
                        phase = Phase.Connected
                        onPaired(host.id, state.fingerprint)
                        mine.clipboardEnable(toggles.clipboard)
                        onConnected()
                    }
                    is LinkState.Closed -> {
                        link = null
                        if (state.why == Failure.WrongPin) refused = host.address to host.code
                        phase = Phase.Failed(state.why)
                    }
                }
            }
        }
        mine.start()
    }

    /** Closes the connection without reporting a failure. */
    fun stop() {
        collecting?.cancel()
        collecting = null
        link?.close()
        link = null
    }

    fun selectDisplay(id: Int) {
        link?.selectDisplay(id)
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

    fun showStats(on: Boolean) {
        stats = on
        settings.putBoolean(STATS, on)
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
        reading?.cancel()
        reading = scope.launch {
            val content = withContext(Dispatchers.Default) { clipboard.read() } ?: return@launch
            if (content.data.isEmpty() || !content.isValid || content == lastClip || link !== active) return@launch
            lastClip = content
            active.clipboard(content)
        }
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
        const val STATS = "stats"
    }
}
