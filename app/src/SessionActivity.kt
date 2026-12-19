package dev.mote.client

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ToggleButton

/** One host's desktop. Each host opens in its own task, so several can sit side by side. */
class SessionActivity : Activity() {
    private lateinit var host: Host
    private lateinit var screen: ScreenView
    private lateinit var notice: View
    private lateinit var status: TextView
    private lateinit var bar: View
    private val toggles = Toggles()
    private var link: Link? = null
    private var lastClip: String? = null
    private var connected = false
    private var denied = false
    private val prefs by lazy { getSharedPreferences("toggles", MODE_PRIVATE) }
    private val clips by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { pushClipboard() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = Host(
            intent.getStringExtra(EXTRA_NAME).orEmpty(),
            intent.getStringExtra(EXTRA_ADDRESS).orEmpty(),
            intent.getStringExtra(EXTRA_PIN).orEmpty(),
        )
        title = host.name
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        screen = ScreenView(this)
        status = TextView(this)
        notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(status)
            addView(Button(context).apply {
                text = "Reconnect"
                setOnClickListener {
                    denied = false
                    connect()
                }
            })
        }
        val tools = LinearLayout(this).apply {
            visibility = View.GONE
            addView(toggle("Mouse", "mouse") {
                if (!it) link?.releaseMouse()
                toggles.mouse = it
            })
            addView(toggle("Keys", "keys") {
                if (!it) link?.releaseKeys()
                toggles.keys = it
            })
            addView(toggle("Clipboard", "clipboard") {
                toggles.clipboard = it
                link?.clipboardEnable(it)
            })
            addView(Button(context).apply {
                text = "Keyboard"
                isFocusable = false
                setOnClickListener { toggleKeyboard() }
            })
        }
        bar = LinearLayout(this).apply {
            alpha = 0.7f
            visibility = View.GONE
            addView(tools)
            addView(Button(context).apply {
                text = "Menu"
                isFocusable = false
                setOnClickListener { tools.visibility = if (tools.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            })
        }
        val wrap = FrameLayout.LayoutParams.WRAP_CONTENT
        setContentView(FrameLayout(this).apply {
            addView(screen)
            addView(bar, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END))
            addView(notice, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
        })
        clips.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        clips.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    private fun toggle(label: String, key: String, apply: (Boolean) -> Unit) = ToggleButton(this).apply {
        textOn = label
        textOff = "$label off"
        isChecked = prefs.getBoolean(key, true)
        isFocusable = false
        apply(isChecked)
        setOnCheckedChangeListener { _, on ->
            prefs.edit().putBoolean(key, on).apply()
            apply(on)
        }
    }

    private fun headsetClip(): String? =
        clips.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    /**
     * Headset to host. Android lets only the focused app read the clipboard, so this also runs on focus.
     * A clipboard that arrived from one host reaches the others this way, when their panel takes focus.
     */
    private fun pushClipboard() {
        val active = link ?: return
        if (!connected || !toggles.clipboard || !hasWindowFocus()) return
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
        // A wrong PIN counts toward the host's lockout, so only the Reconnect button retries it.
        if (!denied) connect()
    }

    override fun onStop() {
        super.onStop()
        link?.close()
    }

    private fun connect() {
        val address = host.address.substringBefore(':')
        val port = host.address.substringAfter(':', "").toIntOrNull() ?: DEFAULT_PORT
        link?.close()
        connected = false
        // Picks up a PIN or name corrected in the host list since this panel opened.
        host = Hosts.load(this).firstOrNull { it.address == host.address } ?: host
        title = host.name
        status.text = "Connecting to ${host.name}"
        notice.visibility = View.VISIBLE
        lateinit var mine: Link
        mine = Link(
            address, port, host.pin, toggles,
            onFrame = screen::show,
            onClipboard = { text ->
                runOnUiThread {
                    if (link === mine && toggles.clipboard) {
                        lastClip = text
                        clips.setPrimaryClip(ClipData.newPlainText(host.name, text))
                    }
                }
            },
            onConnected = {
                runOnUiThread {
                    if (link === mine) {
                        // The host's clipboard wins at connect; only later headset copies go across.
                        if (hasWindowFocus()) lastClip = headsetClip()
                        connected = true
                        mine.clipboardEnable(toggles.clipboard)
                        notice.visibility = View.GONE
                        bar.visibility = View.VISIBLE
                        screen.requestFocus()
                    }
                }
            },
            onClosed = { reason ->
                runOnUiThread {
                    if (link === mine) {
                        link = null
                        screen.link = null
                        connected = false
                        denied = reason == WRONG_PIN
                        status.text = "${host.name}: $reason"
                        notice.visibility = View.VISIBLE
                        bar.visibility = View.GONE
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
            screen.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        screen.requestFocus()
        if (shown) input.hideSoftInputFromWindow(screen.windowToken, 0) else input.showSoftInput(screen, 0)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val active = link
        val system = event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem
        if (active == null || !toggles.keys || notice.visibility == View.VISIBLE || system) return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> active.key(true, event.keyCode)
            KeyEvent.ACTION_UP -> active.key(false, event.keyCode)
        }
        return true
    }

    companion object {
        private const val EXTRA_NAME = "name"
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_PIN = "pin"

        /** The data URI makes each host its own document: opening it again returns to its panel. */
        fun open(context: Context, host: Host) {
            context.startActivity(
                Intent(context, SessionActivity::class.java)
                    .setData(Uri.fromParts("mote", host.address, null))
                    .putExtra(EXTRA_NAME, host.name)
                    .putExtra(EXTRA_ADDRESS, host.address)
                    .putExtra(EXTRA_PIN, host.pin)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT),
            )
        }
    }
}
