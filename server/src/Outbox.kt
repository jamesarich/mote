package dev.mote.server

import kotlinx.coroutines.channels.Channel

/**
 * What one client is waiting to be sent. Control messages keep their order, the cursor shape and position and frames
 * only keep what is still current, and the drop rule of PROTOCOL.md decides which frames are kept. A client whose
 * queued control messages pass [maxControlBytes] is not reading, and [onOverflow] closes it.
 */
internal class Outbox(
    private val video: Boolean,
    private val maxControlBytes: Int = MAX_CONTROL_BYTES,
    private val now: () -> Long = System::nanoTime,
    private val onOverflow: () -> Unit = {},
) {
    private val lock = Any()
    private val control = ArrayDeque<ByteArray>()
    private var controlBytes = 0
    private val frames = ArrayDeque<ByteArray>()
    private var shape: ByteArray? = null
    private var cursor: ByteArray? = null
    private var owner: Any? = null
    private var needKeyframe = video
    private var lastAsk = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun control(message: ByteArray) {
        var overflow = false
        synchronized(lock) {
            if (controlBytes + message.size > maxControlBytes) {
                overflow = true
            } else {
                control.addLast(message)
                controlBytes += message.size
            }
        }
        if (overflow) onOverflow() else wakeWriter()
    }

    // Conflated: a wake already pending covers this one.
    private fun wakeWriter() {
        val _ = wake.trySend(Unit)
    }

    fun shape(message: ByteArray) {
        synchronized(lock) { shape = message }
        wakeWriter()
    }

    fun cursor(message: ByteArray) {
        synchronized(lock) { cursor = message }
        wakeWriter()
    }

    /** Accepts frames from [source] only, starting with [seed] for jpeg. Returns true when a keyframe must be requested. */
    fun attach(source: Any, seed: ByteArray?): Boolean {
        synchronized(lock) {
            owner = source
            frames.clear()
            needKeyframe = video
            lastAsk = now()
            if (!video && seed != null) frames.addLast(seed)
        }
        wakeWriter()
        return video
    }

    fun detach() {
        synchronized(lock) {
            owner = null
            frames.clear()
        }
    }

    /**
     * Returns true when the encoder must be asked for a keyframe: because this client fell behind, or because it is
     * still waiting for one a second after the last ask.
     */
    fun offerFrame(source: Any, message: ByteArray, keyframe: Boolean): Boolean {
        var wanted = false
        synchronized(lock) {
            if (owner !== source) return false
            when {
                !video -> {
                    frames.clear()
                    frames.addLast(message)
                }
                keyframe -> {
                    needKeyframe = false
                    frames.clear()
                    frames.addLast(message)
                }
                needKeyframe -> {
                    val time = now()
                    if (time - lastAsk >= KEYFRAME_RETRY_NANOS) {
                        lastAsk = time
                        wanted = true
                    }
                }
                frames.size >= MAX_PENDING_FRAMES -> {
                    frames.clear()
                    needKeyframe = true
                    lastAsk = now()
                    wanted = true
                }
                else -> frames.addLast(message)
            }
        }
        wakeWriter()
        return wanted
    }

    /** Waits for something to send, then takes all of it: control first, then the cursor shape and position, then frames. */
    suspend fun next(): List<ByteArray> {
        while (true) {
            synchronized(lock) {
                if (control.isNotEmpty() || shape != null || cursor != null || frames.isNotEmpty()) {
                    val out = ArrayList<ByteArray>(control.size + frames.size + 2)
                    out.addAll(control)
                    control.clear()
                    controlBytes = 0
                    shape?.let { out.add(it) }
                    shape = null
                    cursor?.let { out.add(it) }
                    cursor = null
                    out.addAll(frames)
                    frames.clear()
                    return out
                }
            }
            wake.receive()
        }
    }

    fun close() {
        wake.close()
    }

    companion object {
        const val MAX_PENDING_FRAMES = 3
        const val MAX_CONTROL_BYTES = 1 shl 20
        const val KEYFRAME_RETRY_NANOS = 1_000_000_000L
    }
}
