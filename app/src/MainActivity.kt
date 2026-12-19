@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.mote.client

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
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
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The host list. Tapping a host opens its session in a separate task. */
class MainActivity : ComponentActivity() {
    private val hosts = mutableStateListOf<Host>()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MoteTheme {
                HostListScreen(
                    hosts = hosts,
                    onOpen = { SessionActivity.open(this, it) },
                    onSave = { host, index ->
                        Hosts.put(this, host, index)
                        reload()
                    },
                    onRemove = { host ->
                        Hosts.remove(this, host.id)
                        reload()
                    },
                )
            }
        }
        openFromIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        reload()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromIntent(intent)
    }

    private fun reload() {
        hosts.clear()
        hosts.addAll(Hosts.load(this))
    }

    // `adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e pin <pin> [-e name <name>]`
    // saves a host and opens it, which skips typing in the headset. Debug builds only: the launcher is
    // exported, and no other app should be able to point the headset at a host of its choosing.
    private fun openFromIntent(intent: Intent) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val address = Host.normalize(intent.getStringExtra("host") ?: return) ?: return
        intent.removeExtra("host")
        val known = Hosts.load(this).firstOrNull { it.address == address }
        val name = intent.getStringExtra("name") ?: known?.name ?: address
        val made = Host.of(name, address, intent.getStringExtra("pin").orEmpty()) ?: return
        val host = if (known == null) made else made.copy(id = known.id)
        Hosts.put(this, host)
        reload()
        SessionActivity.open(this, host)
    }
}

@Composable
private fun HostListScreen(
    hosts: List<Host>,
    onOpen: (Host) -> Unit,
    onSave: (Host, Int) -> Unit,
    onRemove: (Host) -> Unit,
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                subtitle = { Text(stringResource(R.string.tagline), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text(stringResource(R.string.add_host)) },
                icon = { Icon(MoteIcons.Add, contentDescription = null) },
                onClick = { adding = true },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding ->
        if (hosts.isEmpty()) {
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
                                        message = context.getString(R.string.host_removed, host.name),
                                        actionLabel = context.getString(R.string.undo),
                                        duration = SnackbarDuration.Long,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) onSave(host, index)
                                }
                            },
                            modifier = Modifier.widthIn(max = 640.dp),
                        )
                    }
                }
            }
        }
    }

    if (adding) {
        HostDialog(host = null, others = hosts, onDismiss = { adding = false }) {
            onSave(it, Int.MAX_VALUE)
            adding = false
        }
    }
    hosts.firstOrNull { it.id == editingId }?.let { current ->
        HostDialog(host = current, others = hosts, onDismiss = { editingId = null }) {
            onSave(it, Int.MAX_VALUE)
            editingId = null
        }
    }
}

@Composable
private fun HostCard(host: Host, onOpen: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    val open = stringResource(R.string.open_named_host, host.name)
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
            headlineContent = { Text(host.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(host.address, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(MoteIcons.Desktop, contentDescription = null) },
            trailingContent = {
                Row {
                    val edit = stringResource(R.string.edit_named_host, host.name)
                    Tip(edit) { IconButton(onClick = onEdit) { Icon(MoteIcons.Edit, contentDescription = edit) } }
                    val remove = stringResource(R.string.remove_named_host, host.name)
                    Tip(remove) { IconButton(onClick = onRemove) { Icon(MoteIcons.Delete, contentDescription = remove) } }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(modifier.padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(MoteIcons.Desktop, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.empty_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(top = 24.dp),
        )
        Text(
            stringResource(R.string.empty_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp).widthIn(max = 420.dp),
        )
    }
}

/** Adds a host, or edits [host]. [others] are the saved hosts an address must not repeat. */
@Composable
private fun HostDialog(host: Host?, others: List<Host>, onDismiss: () -> Unit, onSave: (Host) -> Unit) {
    var name by rememberSaveable { mutableStateOf(host?.name.orEmpty()) }
    var address by rememberSaveable { mutableStateOf(host?.address.orEmpty()) }
    var pin by rememberSaveable { mutableStateOf(host?.pin.orEmpty()) }
    val normalized = Host.normalize(address)
    val duplicate = others.firstOrNull { it.address == normalized && it.id != host?.id }
    val addressError = when {
        address.isBlank() -> null
        normalized == null -> stringResource(R.string.error_address)
        duplicate != null -> stringResource(R.string.error_duplicate, duplicate.name)
        else -> null
    }
    val result = if (duplicate == null) {
        if (host == null) Host.of(name, address, pin) else Host.of(name, address, pin, host.id)
    } else {
        null
    }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (host == null) R.string.add_host else R.string.edit_host)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().focusRequester(first),
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.field_address)) },
                    supportingText = { Text(addressError ?: stringResource(R.string.field_address_hint)) },
                    isError = addressError != null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { typed -> pin = typed.filter { it in '0'..'9' } },
                    label = { Text(stringResource(R.string.field_pin)) },
                    supportingText = { Text(stringResource(R.string.field_pin_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { result?.let(onSave) }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { result?.let(onSave) }, enabled = result != null) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
