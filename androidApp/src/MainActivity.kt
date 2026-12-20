package dev.mote.client

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The host list. Tapping a host opens its session in a separate task. */
class MainActivity : ComponentActivity() {
    private val hosts = mutableStateListOf<Host>()
    private val store by lazy { Hosts(AndroidSettings(this, "hosts")) }

    override fun onCreate(savedInstanceState: Bundle?) {
        WindowCompat.enableEdgeToEdge(window)
        super.onCreate(savedInstanceState)
        setContent {
            MoteTheme {
                val found by remember { discoverHosts(applicationContext) }.collectAsStateWithLifecycle(emptyList())
                HostListScreen(
                    hosts = hosts,
                    found = found,
                    onOpen = { SessionActivity.open(this, it) },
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
        hosts.addAll(store.load())
    }

    // `adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e code <pairing code> [-e name <name>]`
    // saves a host and opens it, which skips typing in the headset. Debug builds only: the launcher is
    // exported, and no other app should be able to point the headset at a host of its choosing.
    private fun openFromIntent(intent: Intent) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val address = intent.getStringExtra("host") ?: return
        intent.removeExtra("host")
        val host = store.putByAddress(intent.getStringExtra("name"), address, intent.getStringExtra("code").orEmpty()) ?: return
        reload()
        SessionActivity.open(this, host)
    }
}
