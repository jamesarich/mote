@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.mote.client

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowInsets as ViewInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private sealed interface Phase {
    data object Connecting : Phase

    data object Connected : Phase

    data class Failed(val why: Failure) : Phase
}

/** One host's desktop. Each host opens in its own task, so several can sit side by side. */
class SessionActivity : ComponentActivity() {
    private lateinit var screen: ScreenView
    private val toggles = Toggles()
    private var link: Link? = null
    private var lastClip: String? = null

    // The PIN a host refused. It counts toward the host's lockout, so it is not sent again.
    private var refusedPin: String? = null
    private var host by mutableStateOf(Host("", "", "", ""))
    private var phase by mutableStateOf<Phase>(Phase.Connecting)
    private var mouse by mutableStateOf(true)
    private var keys by mutableStateOf(true)
    private var clipboard by mutableStateOf(true)
    private val prefs by lazy { getSharedPreferences("toggles", MODE_PRIVATE) }
    private val clips by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { pushClipboard() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        mouse = prefs.getBoolean("mouse", true)
        keys = prefs.getBoolean("keys", true)
        clipboard = prefs.getBoolean("clipboard", true)
        toggles.mouse = mouse
        toggles.keys = keys
        toggles.clipboard = clipboard

        // The controls are a sibling above the picture, not its parent: touches, hovers and scrolls
        // that no control takes fall through to the picture as plain view events.
        screen = ScreenView(this)
        val controls = ComposeView(this).apply {
            setContent {
                MoteTheme(dark = true) {
                    SessionOverlay(
                        host = host,
                        phase = phase,
                        mouse = mouse,
                        keys = keys,
                        clipboard = clipboard,
                        onMouse = { applyMouse(it) },
                        onKeys = { applyKeys(it) },
                        onClipboard = { applyClipboard(it) },
                        onKeyboard = ::toggleKeyboard,
                        onReconnect = ::connect,
                        onHostList = { startActivity(Intent(this@SessionActivity, MainActivity::class.java)) },
                    )
                }
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(screen)
            addView(controls)
        })
        clips.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        clips.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    // A control that was just used must not keep view focus, or the on-screen keyboard loses the picture.
    private fun applyMouse(on: Boolean) {
        if (!on) link?.releaseMouse()
        mouse = on
        toggles.mouse = on
        prefs.edit().putBoolean("mouse", on).apply()
        screen.requestFocus()
    }

    private fun applyKeys(on: Boolean) {
        if (!on) link?.releaseKeys()
        keys = on
        toggles.keys = on
        prefs.edit().putBoolean("keys", on).apply()
        screen.requestFocus()
    }

    private fun applyClipboard(on: Boolean) {
        clipboard = on
        toggles.clipboard = on
        prefs.edit().putBoolean("clipboard", on).apply()
        link?.clipboardEnable(on)
        screen.requestFocus()
    }

    private fun headsetClip(): String? =
        clips.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    /**
     * Headset to host. Android lets only the focused app read the clipboard, so this also runs on focus.
     * A clipboard that arrived from one host reaches the others this way, when their panel takes focus.
     */
    private fun pushClipboard() {
        val active = link ?: return
        if (phase != Phase.Connected || !toggles.clipboard || !hasWindowFocus()) return
        val text = headsetClip() ?: return
        if (text.isEmpty() || text == lastClip || text.toByteArray().size > MAX_CLIP_BYTES) return
        lastClip = text
        active.clipboard(text)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            pushClipboard()
        } else {
            // The ups for anything still held would go to whichever panel has focus next.
            link?.releaseKeys()
            link?.releaseMouse()
        }
    }

    override fun onStart() {
        super.onStart()
        // Picks up edits made in the host list while this panel was in the background.
        val saved = Hosts.find(this, intent.getStringExtra(EXTRA_ID).orEmpty())
        if (saved == null) {
            finishAndRemoveTask()
            return
        }
        host = saved
        title = saved.name
        if (saved.pin == refusedPin) phase = Phase.Failed(Failure.WrongPin) else connect()
    }

    override fun onStop() {
        super.onStop()
        link?.close()
        link = null
        screen.link = null
    }

    private fun connect() {
        link?.close()
        refusedPin = null
        phase = Phase.Connecting
        val target = host
        lateinit var mine: Link
        mine = Link(
            target.hostName, target.port, target.pin, toggles,
            onFrame = screen::show,
            onClipboard = { text ->
                runOnUiThread {
                    if (link === mine && toggles.clipboard) {
                        lastClip = text
                        clips.setPrimaryClip(ClipData.newPlainText(target.name, text))
                    }
                }
            },
            onConnected = {
                runOnUiThread {
                    if (link === mine) {
                        // The host's clipboard wins at connect; only later headset copies go across.
                        if (hasWindowFocus()) lastClip = headsetClip()
                        phase = Phase.Connected
                        mine.clipboardEnable(toggles.clipboard)
                        screen.requestFocus()
                    }
                }
            },
            onClosed = { why ->
                runOnUiThread {
                    if (link === mine) {
                        link = null
                        screen.link = null
                        if (why == Failure.WrongPin) refusedPin = target.pin
                        phase = Phase.Failed(why)
                    }
                }
            },
        )
        link = mine
        screen.link = mine
        mine.start()
    }

    private fun toggleKeyboard() {
        val input = getSystemService(InputMethodManager::class.java)
        val shown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            screen.rootWindowInsets?.isVisible(ViewInsets.Type.ime()) == true
        screen.requestFocus()
        if (shown) input.hideSoftInputFromWindow(screen.windowToken, 0) else input.showSoftInput(screen, 0)
    }

    // While connected with keyboard input on, every key belongs to the host, Tab and arrows included.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val active = link
        val system = event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem
        if (active == null || !toggles.keys || phase != Phase.Connected || system) return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> active.key(true, event.keyCode)
            KeyEvent.ACTION_UP -> active.key(false, event.keyCode)
        }
        return true
    }

    companion object {
        private const val EXTRA_ID = "id"

        /** The data URI makes each host its own document: opening it again returns to its panel. */
        fun open(context: Context, host: Host) {
            context.startActivity(
                Intent(context, SessionActivity::class.java)
                    .setData(Uri.fromParts("mote", host.id, null))
                    .putExtra(EXTRA_ID, host.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT),
            )
        }
    }
}

@Composable
private fun SessionOverlay(
    host: Host,
    phase: Phase,
    mouse: Boolean,
    keys: Boolean,
    clipboard: Boolean,
    onMouse: (Boolean) -> Unit,
    onKeys: (Boolean) -> Unit,
    onClipboard: (Boolean) -> Unit,
    onKeyboard: () -> Unit,
    onReconnect: () -> Unit,
    onHostList: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        if (phase == Phase.Connected) {
            SessionControls(
                host.name, mouse, keys, clipboard, onMouse, onKeys, onClipboard, onKeyboard,
                Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp),
            )
        } else {
            // Dims the last frame and takes every touch while there is no host to send it to.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    }
                    .windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.Center,
            ) { StatusCard(host, phase, onReconnect, onHostList) }
        }
    }
}

@Composable
private fun StatusCard(host: Host, phase: Phase, onReconnect: () -> Unit, onHostList: () -> Unit) {
    ElevatedCard(Modifier.padding(24.dp).widthIn(max = 400.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(
            Modifier.padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (phase is Phase.Failed) {
                val (title, body) = when (phase.why) {
                    Failure.WrongPin -> stringResource(R.string.wrong_pin_title, host.name) to stringResource(R.string.wrong_pin_body)
                    Failure.Unreachable ->
                        stringResource(R.string.unreachable_title, host.name) to stringResource(R.string.unreachable_body, host.address)
                    Failure.Dropped -> stringResource(R.string.dropped_title, host.name) to stringResource(R.string.dropped_body)
                    Failure.BadData -> stringResource(R.string.bad_data_title, host.name) to stringResource(R.string.bad_data_body)
                }
                Icon(MoteIcons.Warning, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error)
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                // A refused PIN is not sent again; the way forward is to correct it.
                if (phase.why == Failure.WrongPin) {
                    Button(onClick = onHostList) { Text(stringResource(R.string.open_host_list)) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onHostList) { Text(stringResource(R.string.open_host_list)) }
                        Button(onClick = onReconnect) { Text(stringResource(R.string.reconnect)) }
                    }
                }
            } else {
                LoadingIndicator(Modifier.size(56.dp))
                Text(
                    stringResource(R.string.connecting_to, host.name),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A floating toolbar that collapses to one button, so the host's own screen stays clear. */
@Composable
private fun SessionControls(
    hostName: String,
    mouse: Boolean,
    keys: Boolean,
    clipboard: Boolean,
    onMouse: (Boolean) -> Unit,
    onKeys: (Boolean) -> Unit,
    onClipboard: (Boolean) -> Unit,
    onKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = open,
        modifier = modifier,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
        trailingContent = {
            ControlToggle(stringResource(R.string.toggle_mouse), MoteIcons.Mouse, mouse, onMouse)
            ControlToggle(stringResource(R.string.toggle_keys), MoteIcons.Keys, keys, onKeys)
            ControlToggle(stringResource(R.string.toggle_clipboard), MoteIcons.Clipboard, clipboard, onClipboard)
            val keyboard = stringResource(R.string.on_screen_keyboard)
            Tip(keyboard, TooltipAnchorPosition.Below) {
                IconButton(onClick = onKeyboard) { Icon(MoteIcons.OnScreenKeyboard, contentDescription = keyboard) }
            }
        },
    ) {
        val label = if (open) stringResource(R.string.hide_controls) else stringResource(R.string.show_controls, hostName)
        Tip(label, TooltipAnchorPosition.Below) {
            IconButton(onClick = { open = !open }) {
                Icon(if (open) MoteIcons.ExpandLess else MoteIcons.ExpandMore, contentDescription = label)
            }
        }
    }
}

@Composable
private fun ControlToggle(label: String, icon: ImageVector, checked: Boolean, onChange: (Boolean) -> Unit) {
    val state = stringResource(if (checked) R.string.state_on else R.string.state_off)
    Tip(label, TooltipAnchorPosition.Below) {
        FilledTonalIconToggleButton(
            checked = checked,
            onCheckedChange = onChange,
            shapes = IconButtonDefaults.toggleableShapes(),
            modifier = Modifier.semantics { stateDescription = state },
        ) { Icon(icon, contentDescription = label) }
    }
}
