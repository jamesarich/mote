package dev.mote.host

import dev.mote.protocol.AwtClip
import dev.mote.protocol.ClipContent
import dev.mote.server.HostClipboard
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val POLL_MILLIS = 500L

/** The system clipboard, polled for changes. */
class AwtClipboard : HostClipboard {
    private val system get() = Toolkit.getDefaultToolkit().systemClipboard

    @Volatile private var quietUntil = 0L

    override val content: Flow<ClipContent> = flow {
        var last: Any? = null
        while (true) {
            if (System.nanoTime() >= quietUntil) {
                val current = AwtClip.mark(system)
                if (current != null && current != last) {
                    last = current
                    AwtClip.read(system)?.let { emit(it) }
                }
            }
            delay(POLL_MILLIS)
        }
    }.flowOn(Dispatchers.IO)

    override fun write(content: ClipContent) {
        AwtClip.transferable(content)?.let { system.setContents(it, null) }
    }

    /** What the clipboard holds as a whole, or null when it is empty or unreadable. */
    fun snapshot(): Transferable? = try {
        system.getContents(null)
    } catch (_: IllegalStateException) {
        null
    }

    fun restore(contents: Transferable?) {
        system.setContents(contents ?: StringSelection(""), null)
    }

    /** Puts [text] on the clipboard without it being reported as a change for the next [quietMillis]. */
    fun writeQuietly(text: String, quietMillis: Long) {
        quietUntil = System.nanoTime() + quietMillis * 1_000_000
        system.setContents(StringSelection(text), null)
    }
}
