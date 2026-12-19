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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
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
        reload()
        setContent {
            MoteTheme {
                HostListScreen(
                    hosts = hosts,
                    onOpen = { SessionActivity.open(this, it) },
                    onSave = { host, replacing ->
                        Hosts.put(this, host, replacing)
                        reload()
                    },
                    onRemove = { host ->
                        Hosts.save(this, Hosts.load(this) - host)
                        reload()
                    },
                    onRestore = { saved ->
                        Hosts.save(this, saved)
                        reload()
                    },
                )
            }
        }
        openFromIntent(intent)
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
        val address = intent.getStringExtra("host") ?: return
        val host = Host.of(intent.getStringExtra("name") ?: address, address, intent.getStringExtra("pin").orEmpty()) ?: return
        intent.removeExtra("host")
        Hosts.put(this, host)
        reload()
        SessionActivity.open(this, host)
    }
}

@Composable
private fun HostListScreen(
    hosts: List<Host>,
    onOpen: (Host) -> Unit,
    onSave: (Host, Host?) -> Unit,
    onRemove: (Host) -> Unit,
    onRestore: (List<Host>) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Host?>(null) }
    val undo = stringResource(R.string.undo)
    val removedMessage = stringResource(R.string.host_removed)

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
                items(hosts, key = { it.address }) { host ->
                    // An XR panel can be far wider than a card should be.
                    Box(Modifier.fillMaxWidth().animateItem(), contentAlignment = Alignment.TopCenter) {
                    HostCard(
                        host = host,
                        onOpen = { onOpen(host) },
                        onEdit = { editing = host },
                        onRemove = {
                            val before = hosts.toList()
                            onRemove(host)
                            scope.launch {
                                val result = snackbars.showSnackbar(
                                    message = removedMessage.format(host.name),
                                    actionLabel = undo,
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed) onRestore(before)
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
        HostDialog(host = null, onDismiss = { adding = false }) {
            onSave(it, null)
            adding = false
        }
    }
    editing?.let { current ->
        HostDialog(host = current, onDismiss = { editing = null }) {
            onSave(it, current)
            editing = null
        }
    }
}

@Composable
private fun HostCard(host: Host, onOpen: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Card(onClick = onOpen, modifier = modifier.fillMaxWidth()) {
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

@Composable
private fun HostDialog(host: Host?, onDismiss: () -> Unit, onSave: (Host) -> Unit) {
    var name by rememberSaveable { mutableStateOf(host?.name.orEmpty()) }
    var address by rememberSaveable { mutableStateOf(host?.address.orEmpty()) }
    var pin by rememberSaveable { mutableStateOf(host?.pin.orEmpty()) }
    val result = Host.of(name, address, pin)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (host == null) R.string.add_host else R.string.edit_host)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.field_address)) },
                    placeholder = { Text(stringResource(R.string.field_address_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit) },
                    label = { Text(stringResource(R.string.field_pin)) },
                    supportingText = { Text(stringResource(R.string.field_pin_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { result?.let(onSave) }, enabled = result != null) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
