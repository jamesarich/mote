package dev.mote.client

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView

/** One host's desktop. Each host opens in its own task, so several can sit side by side. */
class SessionActivity : ComponentActivity() {
    private lateinit var screen: ScreenView
    private lateinit var session: Session
    private var host by mutableStateOf(Host("", "", "", ""))
    private val hosts by lazy { Hosts(AndroidSettings(this, "hosts")) }
    private val clips by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { session.pushClipboard() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        screen = ScreenView(this)
        session = Session(
            settings = AndroidSettings(this, "toggles"),
            clipboard = object : LocalClipboard {
                override fun read(): String? =
                    clips.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

                override fun write(label: String, text: String) = clips.setPrimaryClip(ClipData.newPlainText(label, text))
            },
            ui = { runOnUiThread(it) },
            frames = {
                // The view keeps each frame for redraws and hands back the one before it to decode into.
                val options = BitmapFactory.Options().apply { inMutable = true }
                val sink = { buffer: ByteArray, length: Int ->
                    val bitmap = try {
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    } catch (_: IllegalArgumentException) {
                        options.inBitmap = null
                        BitmapFactory.decodeByteArray(buffer, 0, length, options)
                    }
                    if (bitmap != null) options.inBitmap = screen.show(bitmap)
                }
                sink
            },
            onConnected = { screen.requestFocus() },
        )
        screen.session = session

        // The controls are a sibling above the picture, not its parent: touches, hovers and scrolls
        // that no control takes fall through to the picture as plain view events.
        val controls = ComposeView(this).apply {
            setContent {
                MoteTheme(dark = true) {
                    // A control that was just used must not keep view focus, or the on-screen keyboard loses the picture.
                    SessionOverlay(
                        host = host,
                        session = session,
                        onUsed = { screen.requestFocus() },
                        onKeyboard = ::toggleKeyboard,
                        onReconnect = { session.connect(host) },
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

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        session.focusChanged(hasFocus)
    }

    override fun onStart() {
        super.onStart()
        // Picks up edits made in the host list while this panel was in the background.
        val saved = hosts.find(intent.getStringExtra(EXTRA_ID).orEmpty())
        if (saved == null) {
            finishAndRemoveTask()
            return
        }
        host = saved
        title = saved.name
        session.connect(saved)
    }

    override fun onStop() {
        super.onStop()
        session.stop()
    }

    private fun toggleKeyboard() {
        val input = getSystemService(InputMethodManager::class.java)
        val shown = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            screen.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        screen.requestFocus()
        if (shown) input.hideSoftInputFromWindow(screen.windowToken, 0) else input.showSoftInput(screen, 0)
    }

    // While connected with keyboard input on, every key belongs to the host, Tab and arrows included.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val system = event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> null
        }
        if (system || down == null || !session.key(down, event.keyCode)) return super.dispatchKeyEvent(event)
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
