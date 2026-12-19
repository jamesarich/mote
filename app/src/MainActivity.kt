package dev.mote.client

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

data class Host(val name: String, val address: String, val pin: String)

/** Saved hosts, one per line as name, address and PIN separated by tabs. */
object Hosts {
    private fun prefs(context: Context) = context.getSharedPreferences("hosts", Context.MODE_PRIVATE)

    fun load(context: Context): List<Host> =
        prefs(context).getString("list", "").orEmpty().lines().mapNotNull { line ->
            line.split('\t').takeIf { it.size == 3 }?.let { Host(it[0], it[1], it[2]) }
        }

    fun save(context: Context, hosts: List<Host>) {
        val text = hosts.joinToString("\n") { "${it.name}\t${it.address}\t${it.pin}" }
        prefs(context).edit().putString("list", text).apply()
    }

    /** Adds [host], replacing a saved one with the same address. */
    fun put(context: Context, host: Host) = save(context, load(context).filter { it.address != host.address } + host)
}

/** The host list. Tapping a host opens its session in a separate task. */
class MainActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = field("Name, for example Desk Mac", InputType.TYPE_CLASS_TEXT)
        val address = field("Address, for example 192.168.1.20", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val pin = field("PIN shown by the host", InputType.TYPE_CLASS_NUMBER)
        val add = Button(this).apply {
            text = "Add host"
            setOnClickListener {
                val host = host(name.text, address.text, pin.text) ?: return@setOnClickListener
                Hosts.put(context, host)
                listOf(name, address, pin).forEach { it.text.clear() }
                refresh()
            }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pad = (24 * resources.displayMetrics.density).toInt()
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                addView(list)
                addView(name)
                addView(address)
                addView(pin)
                addView(add)
            })
        })
        refresh()
        openFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromIntent(intent)
    }

    // `adb shell am start -n dev.mote.client/.MainActivity -e host <ip> -e pin <pin> [-e name <name>]`
    // saves a host and opens it, which skips typing in the headset. Debug builds only: the launcher is
    // exported, and no other app should be able to point the headset at a host of its choosing.
    private fun openFromIntent(intent: Intent) {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val address = intent.getStringExtra("host") ?: return
        val host = host(intent.getStringExtra("name") ?: address, address, intent.getStringExtra("pin").orEmpty()) ?: return
        intent.removeExtra("host")
        Hosts.put(this, host)
        refresh()
        SessionActivity.open(this, host)
    }

    private fun host(name: CharSequence, address: CharSequence, pin: CharSequence): Host? {
        val clean = listOf(name, address, pin).map { it.toString().replace(Regex("[\\t\\n\\r]"), " ").trim() }
        if (clean[1].isEmpty() || clean[2].isEmpty()) return null
        return Host(clean[0].ifEmpty { clean[1] }, clean[1], clean[2])
    }

    private fun field(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint
        inputType = type
    }

    private fun refresh() {
        list.removeAllViews()
        val hosts = Hosts.load(this)
        if (hosts.isEmpty()) list.addView(TextView(this).apply { text = "No hosts yet. Add one below." })
        for (host in hosts) {
            list.addView(LinearLayout(this).apply {
                addView(
                    Button(context).apply {
                        text = "${host.name}\n${host.address}"
                        setOnClickListener { SessionActivity.open(context, host) }
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(Button(context).apply {
                    text = "Remove"
                    setOnClickListener {
                        Hosts.save(context, Hosts.load(context) - host)
                        refresh()
                    }
                })
            })
        }
    }
}
