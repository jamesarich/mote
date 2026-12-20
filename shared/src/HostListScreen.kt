@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.mote.client

import dev.mote.resources.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun HostListScreen(
    hosts: List<Host>,
    onOpen: (Host) -> Unit,
    onSave: (Host, Int) -> Unit,
    onRemove: (Host) -> Unit,
    found: List<Found> = emptyList(),
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pairing by remember { mutableStateOf<Found?>(null) }
    val nearby = unsaved(found, hosts)

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(Res.string.app_name)) },
                subtitle = { Text(stringResource(Res.string.tagline), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(Res.string.add_host)) },
                icon = { Icon(MoteIcons.Add, contentDescription = null) },
                onClick = { adding = true },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding ->
        if (hosts.isEmpty() && nearby.isEmpty()) {
            EmptyState(Modifier.padding(padding).fillMaxSize())
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                // Bottom room keeps the last card clear of the floating button.
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 96.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(hosts, key = { it.id }) { host ->
                    // An XR panel can be far wider than a card should be.
                    Box(Modifier.fillMaxWidth().animateItem(), contentAlignment = Alignment.TopCenter) {
                        HostCard(
                            host = host,
                            onOpen = { onOpen(host) },
                            onEdit = { editingId = host.id },
                            onRemove = {
                                val index = hosts.indexOf(host)
                                onRemove(host)
                                scope.launch {
                                    val result = snackbars.showSnackbar(
                                        message = getString(Res.string.host_removed, host.name),
                                        actionLabel = getString(Res.string.undo),
                                        duration = SnackbarDuration.Long,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) onSave(host, index)
                                }
                            },
                            modifier = Modifier.widthIn(max = 640.dp),
                        )
                    }
                }
                if (nearby.isNotEmpty()) {
                    item(key = "found") {
                        Box(Modifier.fillMaxWidth().animateItem(), contentAlignment = Alignment.TopCenter) {
                            Text(
                                stringResource(Res.string.found_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(start = 16.dp, top = 12.dp),
                            )
                        }
                    }
                    items(nearby, key = { "found:${it.address}" }) { place ->
                        Box(Modifier.fillMaxWidth().animateItem(), contentAlignment = Alignment.TopCenter) {
                            FoundCard(place, onPair = { pairing = place }, modifier = Modifier.widthIn(max = 640.dp))
                        }
                    }
                }
            }
        }
    }

    if (adding) {
        HostDialog(host = null, found = null, others = hosts, onDismiss = { adding = false }) {
            onSave(it, Int.MAX_VALUE)
            adding = false
        }
    }
    pairing?.let { place ->
        HostDialog(host = null, found = place, others = hosts, onDismiss = { pairing = null }) {
            onSave(it, Int.MAX_VALUE)
            pairing = null
        }
    }
    hosts.firstOrNull { it.id == editingId }?.let { current ->
        HostDialog(host = current, found = null, others = hosts, onDismiss = { editingId = null }) {
            onSave(it, Int.MAX_VALUE)
            editingId = null
        }
    }
}

@Composable
private fun HostCard(host: Host, onOpen: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    val open = stringResource(Res.string.open_named_host, host.name)
    Card(
        onClick = onOpen,
        modifier = modifier.fillMaxWidth().semantics {
            onClick(label = open) {
                onOpen()
                true
            }
        },
    ) {
        ListItem(
            supportingContent = { Text(host.address, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(MoteIcons.Desktop, contentDescription = null) },
            trailingContent = {
                Row {
                    val edit = stringResource(Res.string.edit_named_host, host.name)
                    Tip(edit) { IconButton(onClick = onEdit) { Icon(MoteIcons.Edit, contentDescription = edit) } }
                    val remove = stringResource(Res.string.remove_named_host, host.name)
                    Tip(remove) { IconButton(onClick = onRemove) { Icon(MoteIcons.Delete, contentDescription = remove) } }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) {
            Text(host.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A host seen on the network that is not saved yet. */
@Composable
private fun FoundCard(place: Found, onPair: () -> Unit, modifier: Modifier = Modifier) {
    val pair = stringResource(Res.string.pair_named_host, place.name)
    OutlinedCard(
        onClick = onPair,
        modifier = modifier.fillMaxWidth().semantics {
            onClick(label = pair) {
                onPair()
                true
            }
        },
    ) {
        ListItem(
            supportingContent = { Text(place.address, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(MoteIcons.Add, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) {
            Text(place.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(modifier.padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(MoteIcons.Desktop, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(Res.string.empty_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 24.dp),
        )
        Text(
            stringResource(Res.string.empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp).widthIn(max = 420.dp),
        )
    }
}

/** Adds a host, starting from [found] when it was seen on the network, or edits [host]. [others] are the saved hosts an address must not repeat. */
@Composable
private fun HostDialog(host: Host?, found: Found?, others: List<Host>, onDismiss: () -> Unit, onSave: (Host) -> Unit) {
    val nameField = rememberTextFieldState(host?.name ?: found?.name.orEmpty())
    val addressField = rememberTextFieldState(host?.address ?: found?.address.orEmpty())
    val codeField = rememberTextFieldState(host?.code.orEmpty())
    val name = nameField.text.toString()
    val address = addressField.text.toString()
    val code = codeField.text.toString()
    val normalized = Host.normalize(address)
    val duplicate = others.firstOrNull { it.address == normalized && it.id != host?.id }
    val addressError = when {
        address.isBlank() -> null
        normalized == null -> stringResource(Res.string.error_address)
        duplicate != null -> stringResource(Res.string.error_duplicate, duplicate.name)
        else -> null
    }
    val result = if (duplicate == null) {
        if (host == null) Host.of(name, address, code) else Host.of(name, address, code, host.id)
    } else {
        null
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            first.requestFocus()
        } catch (_: IllegalStateException) {
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (host == null) stringResource(Res.string.add_host) else stringResource(Res.string.edit_host)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    state = nameField,
                    label = { Text(stringResource(Res.string.field_name)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = if (found == null) Modifier.fillMaxWidth().focusRequester(first) else Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    state = addressField,
                    label = { Text(stringResource(Res.string.field_address)) },
                    supportingText = { Text(addressError ?: stringResource(Res.string.field_address_hint)) },
                    isError = addressError != null,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    state = codeField,
                    inputTransformation = { if (!asCharSequence().all { it in '0'..'9' || it == ' ' }) revertAllChanges() },
                    label = { Text(stringResource(Res.string.field_code)) },
                    supportingText = { Text(stringResource(Res.string.field_code_hint)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    onKeyboardAction = { result?.let(onSave) },
                    // A found host only lacks its code.
                    modifier = if (found == null) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().focusRequester(first),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { result?.let(onSave) }, enabled = result != null) { Text(stringResource(Res.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) } },
    )
}
