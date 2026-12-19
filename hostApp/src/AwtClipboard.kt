package dev.mote.host

import dev.mote.server.HostClipboard
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val POLL_MILLIS = 500L

/** The system clipboard, polled for text changes. */
class AwtClipboard : HostClipboard {
    private val system get() = Toolkit.getDefaultToolkit().systemClipboard

    @Volatile private var quietUntil = 0L

    override val text: Flow<String> = flow {
        var last: String? = null
        while (true) {
            if (System.nanoTime() >= quietUntil) {
                val current = read()
                if (!current.isNullOrEmpty() && current != last) {
                    last = current
                    emit(current)
                }
            }
            delay(POLL_MILLIS)
        }
    }.flowOn(Dispatchers.IO)

    override fun write(text: String) {
        system.setContents(StringSelection(text), null)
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
        write(text)
    }

    private fun read(): String? = try {
        if (system.isDataFlavorAvailable(DataFlavor.stringFlavor)) system.getData(DataFlavor.stringFlavor) as? String else null
    } catch (_: Exception) {
        null
    }
}
