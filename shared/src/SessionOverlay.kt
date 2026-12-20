@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.mote.client

import dev.mote.resources.*
import org.jetbrains.compose.resources.stringResource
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import dev.mote.protocol.DisplayInfo
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.mote.protocol.HostMessage

/**
 * What sits over a host's picture: the controls while connected, the status card otherwise.
 * [onUsed] runs after a control is used; [onKeyboard] is null where there is no on-screen keyboard.
 */
@Composable
fun SessionOverlay(
    host: Host,
    session: Session,
    onUsed: () -> Unit,
    onKeyboard: (() -> Unit)?,
    onReconnect: () -> Unit,
    onHostList: () -> Unit,
) {
    val phase = session.phase
    val displays by session.displays.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        if (phase == Phase.Connected) {
            SessionControls(
                hostName = host.name,
                mouse = session.mouse,
                keys = session.keys,
                clipboard = session.clipboardSync,
                stats = session.stats,
                displays = displays,
                onDisplay = {
                    session.selectDisplay(it)
                    onUsed()
                },
                onMouse = {
                    session.allowMouse(it)
                    onUsed()
                },
                onKeys = {
                    session.allowKeys(it)
                    onUsed()
                },
                onClipboard = {
                    session.syncClipboard(it)
                    onUsed()
                },
                onStats = {
                    session.showStats(it)
                    onUsed()
                },
                onKeyboard = onKeyboard,
                modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp),
            )
            if (session.stats) {
                StatsPanel(
                    host = host,
                    session = session,
                    display = displays?.let { all -> all.displays.firstOrNull { it.id == all.selected } },
                    modifier = Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp),
                )
            }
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
                    Failure.WrongPin -> stringResource(Res.string.wrong_pin_title, host.name) to stringResource(Res.string.wrong_pin_body)
                    Failure.WrongCode -> stringResource(Res.string.wrong_code_title, host.name) to stringResource(Res.string.wrong_code_body)
                    Failure.HostChanged ->
                        stringResource(Res.string.host_changed_title, host.name) to stringResource(Res.string.host_changed_body)
                    Failure.Unreachable ->
                        stringResource(Res.string.unreachable_title, host.name) to stringResource(Res.string.unreachable_body, host.address)
                    Failure.Dropped -> stringResource(Res.string.dropped_title, host.name) to stringResource(Res.string.dropped_body)
                    Failure.BadData -> stringResource(Res.string.bad_data_title, host.name) to stringResource(Res.string.bad_data_body)
                }
                Icon(MoteIcons.Warning, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error)
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                // A refused code is not sent again; the way forward is to correct it.
                if (phase.why == Failure.WrongPin || phase.why == Failure.WrongCode || phase.why == Failure.HostChanged) {
                    Button(onClick = onHostList) { Text(stringResource(Res.string.open_host_list)) }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onHostList) { Text(stringResource(Res.string.open_host_list)) }
                        Button(onClick = onReconnect) { Text(stringResource(Res.string.reconnect)) }
                    }
                }
            } else {
                LoadingIndicator(Modifier.size(56.dp))
                Text(
                    stringResource(Res.string.connecting_to, host.name),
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
    stats: Boolean,
    displays: HostMessage.Displays?,
    onDisplay: (Int) -> Unit,
    onMouse: (Boolean) -> Unit,
    onKeys: (Boolean) -> Unit,
    onClipboard: (Boolean) -> Unit,
    onStats: (Boolean) -> Unit,
    onKeyboard: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    HorizontalFloatingToolbar(
        expanded = open,
        modifier = modifier,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
        trailingContent = {
            ControlToggle(stringResource(Res.string.toggle_mouse), MoteIcons.Mouse, mouse, onMouse)
            ControlToggle(stringResource(Res.string.toggle_keys), MoteIcons.Keys, keys, onKeys)
            ControlToggle(stringResource(Res.string.toggle_clipboard), MoteIcons.Clipboard, clipboard, onClipboard)
            ControlToggle(stringResource(Res.string.toggle_stats), MoteIcons.Stats, stats, onStats)
            if (displays != null && displays.displays.size > 1) DisplayPicker(displays, onDisplay)
            // Only where there is an on-screen keyboard to raise.
            if (onKeyboard != null) {
                val keyboard = stringResource(Res.string.on_screen_keyboard)
                Tip(keyboard, TooltipAnchorPosition.Below) {
                    IconButton(onClick = onKeyboard) { Icon(MoteIcons.OnScreenKeyboard, contentDescription = keyboard) }
                }
            }
        },
    ) {
        val label = if (open) stringResource(Res.string.hide_controls) else stringResource(Res.string.show_controls, hostName)
        Tip(label, TooltipAnchorPosition.Below) {
            IconButton(onClick = { open = !open }) {
                Icon(if (open) MoteIcons.ExpandLess else MoteIcons.ExpandMore, contentDescription = label)
            }
        }
    }
}

/** What the connection is doing, refreshed every second. It takes no touches, so the picture under it still does. */
@Composable
private fun StatsPanel(host: Host, session: Session, display: DisplayInfo?, modifier: Modifier = Modifier) {
    val link = session.link ?: return
    val state by link.state.collectAsStateWithLifecycle()
    val open = state as? LinkState.Open ?: return
    var now by remember(link) { mutableStateOf(link.counters()) }
    var rate by remember(link) { mutableStateOf(Rates(0, 0)) }
    LaunchedEffect(link) {
        var mark = TimeSource.Monotonic.markNow()
        while (true) {
            link.ping()
            delay(1000)
            val next = link.counters()
            rate = rates(now, next, mark.elapsedNow().inWholeMilliseconds)
            now = next
            mark = TimeSource.Monotonic.markNow()
        }
    }
    val lines = listOf(
        if (display == null) {
            stringResource(Res.string.stats_codec, codecName(open.codec))
        } else {
            stringResource(Res.string.stats_video, codecName(open.codec), display.width, display.height)
        },
        stringResource(Res.string.stats_rate, rate.framesPerSecond, megabits(rate.kilobitsPerSecond)),
        stringResource(Res.string.stats_keyframes, now.keyframes.toInt()),
        link.timing?.let { stringResource(Res.string.stats_timing, millis(it.roundTripMicros), millis(link.frameAgeMicros)) }
            ?: stringResource(Res.string.stats_timing_waiting),
        open.security,
        stringResource(Res.string.stats_host, host.address, open.fingerprint.take(8)),
    )
    Column(
        modifier
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f), MaterialTheme.shapes.small)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        for (line in lines) {
            Text(line, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = Color.White)
        }
    }
}

@Composable
private fun ControlToggle(label: String, icon: ImageVector, checked: Boolean, onChange: (Boolean) -> Unit) {
    val state = if (checked) stringResource(Res.string.state_on) else stringResource(Res.string.state_off)
    Tip(label, TooltipAnchorPosition.Below) {
        FilledTonalIconToggleButton(
            checked = checked,
            onCheckedChange = onChange,
            shapes = IconButtonDefaults.toggleableShapes(),
            modifier = Modifier.semantics { stateDescription = state },
        ) { Icon(icon, contentDescription = label) }
    }
}

@Composable
private fun DisplayPicker(displays: HostMessage.Displays, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(Res.string.switch_display)
    Box {
        Tip(label, TooltipAnchorPosition.Below) {
            IconButton(onClick = { open = true }) { Icon(MoteIcons.Desktop, contentDescription = label) }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            displays.displays.forEachIndexed { index, display ->
                val name = display.name.ifEmpty { stringResource(Res.string.display_unnamed, index + 1) }
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.display_label, name, display.width, display.height)) },
                    trailingIcon = {
                        if (display.id == displays.selected) Icon(MoteIcons.Check, contentDescription = stringResource(Res.string.state_selected))
                    },
                    onClick = {
                        open = false
                        onSelect(display.id)
                    },
                )
            }
        }
    }
}
