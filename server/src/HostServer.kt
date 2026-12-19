package dev.mote.server

import dev.mote.protocol.ClientMessage
import dev.mote.protocol.Codec
import dev.mote.protocol.CursorFormat
import dev.mote.protocol.Decode
import dev.mote.protocol.HEADER_BYTES
import dev.mote.protocol.MAX_CLIENT_PAYLOAD
import dev.mote.protocol.MAX_CODECS
import dev.mote.protocol.MAX_DISPLAYS
import dev.mote.protocol.MAX_PIN_BYTES
import dev.mote.protocol.Msg
import dev.mote.protocol.Pointer
import dev.mote.protocol.Wire
import io.ktor.network.selector.Selectable
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.network.sockets.port
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import jdk.net.ExtendedSocketOptions
import java.net.StandardSocketOptions
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.nonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val HELLO_MAX_BYTES = 6 + MAX_CODECS + MAX_PIN_BYTES
private const val MAX_SCROLL_NOTCHES = 100f
private const val MAX_DISPLAY_NAME_CHARS = 80
private const val KEEPALIVE_IDLE_SECONDS = 10
private const val KEEPALIVE_INTERVAL_SECONDS = 5
private const val KEEPALIVE_COUNT = 3

private class Group(val request: CaptureRequest) {
    val clients = CopyOnWriteArrayList<Client>()

    @Volatile var last: ByteArray? = null
    @Volatile var job: Job? = null
}

private class Client(
    val socket: Socket,
    val job: Job,
    val codec: Int,
    val maxWidth: Int,
    val maxHeight: Int,
    val cursorChannel: Boolean,
    firstDisplay: Int,
) {
    val outbox = Outbox(video = codec != Codec.JPEG, onOverflow = { close() })
    val display = MutableStateFlow(firstDisplay)

    @Volatile var clipboard = false
    var group: Group? = null
    val heldButtons = HashSet<Int>()
    val heldKeys = HashSet<Int>()
    var scrollX = 0f
    var scrollY = 0f

    fun close() {
        job.cancel()
        socket.close()
    }
}

/**
 * The OS independent half of a host: it accepts clients, applies the host rules of PROTOCOL.md and talks to the
 * machine through the interfaces it is given. [cursor] and [clipboard] are null when the machine offers none.
 */
class HostServer(
    pin: String,
    private val screen: ScreenSource,
    private val displays: DisplayList,
    private val input: InputSink,
    private val clipboard: HostClipboard? = null,
    private val cursor: CursorSource? = null,
    private val config: ServerConfig = ServerConfig(),
    private val log: (String) -> Unit = {},
) {
    private val pin = pin.encodeToByteArray()
    private val attempts = AtomicInteger()
    private val lock = Mutex()
    private val groups = HashMap<CaptureRequest, Group>()
    private val clients = CopyOnWriteArrayList<Client>()
    private var clipJob: Job? = null

    @Volatile private var lastClip: String? = null

    @Volatile private var lastGiven: String? = null

    /** Listens on [host]:[port] until cancelled; [onBound] gets the port actually bound. */
    suspend fun run(host: String, port: Int, onBound: (Int) -> Unit = {}) {
        val selector = SelectorManager(Dispatchers.Default)
        var server: ServerSocket? = null
        try {
            val bound = aSocket(selector).tcp().bind(hostname = host, port = port) { reuseAddress = true }
            server = bound
            onBound(bound.port)
            supervisorScope {
                val scope = this
                while (true) {
                    val socket = bound.accept()
                    enableKeepAlive(socket)
                    launch { serve(scope, socket) }
                }
            }
        } finally {
            server?.close()
            selector.close()
        }
    }

    private fun enableKeepAlive(socket: Socket) {
        try {
            val channel = (socket as Selectable).channel as SocketChannel
            channel.setOption(StandardSocketOptions.SO_KEEPALIVE, true)
            if (channel.supportedOptions().contains(ExtendedSocketOptions.TCP_KEEPIDLE)) {
                channel.setOption(ExtendedSocketOptions.TCP_KEEPIDLE, KEEPALIVE_IDLE_SECONDS)
                channel.setOption(ExtendedSocketOptions.TCP_KEEPINTERVAL, KEEPALIVE_INTERVAL_SECONDS)
                channel.setOption(ExtendedSocketOptions.TCP_KEEPCOUNT, KEEPALIVE_COUNT)
            }
        } catch (e: Exception) {
            log("keepalive unavailable: ${e.message}")
        }
    }

    private suspend fun serve(scope: CoroutineScope, socket: Socket) {
        val job = currentCoroutineContext().job
        try {
            val input = socket.openReadChannel()
            val output = socket.openWriteChannel(autoFlush = false)
            val hello = authenticate(input, output) ?: return
            session(scope, socket, job, hello, input, output)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log("connection ended: ${e.message}")
        } finally {
            socket.close()
        }
    }

    private suspend fun authenticate(input: ByteReadChannel, output: ByteWriteChannel): ClientMessage.Hello? {
        val hello = withTimeoutOrNull(config.helloDeadlineMillis) { readHello(input) } ?: return null
        val reserved = reserveAttempt()
        if (reserved && MessageDigest.isEqual(hello.pin.encodeToByteArray(), pin)) {
            attempts.decrementAndGet()
            return hello
        }
        log("wrong PIN or locked out")
        delay(config.deniedDelayMillis)
        output.writeFully(Wire.denied())
        output.flush()
        return null
    }

    private fun reserveAttempt(): Boolean {
        while (true) {
            val count = attempts.get()
            if (count >= config.maxAuthFailures) return false
            if (attempts.compareAndSet(count, count + 1)) return true
        }
    }

    private suspend fun readHello(input: ByteReadChannel): ClientMessage.Hello? {
        val header = ByteArray(HEADER_BYTES)
        input.readFully(header)
        val length = Wire.payloadLength(header)
        if ((header[0].toInt() and 0xFF) != Msg.HELLO || length !in 0..HELLO_MAX_BYTES) return null
        val payload = ByteArray(length)
        input.readFully(payload)
        return Decode.client(Msg.HELLO, payload) as? ClientMessage.Hello
    }

    private suspend fun session(
        scope: CoroutineScope,
        socket: Socket,
        job: Job,
        hello: ClientMessage.Hello,
        input: ByteReadChannel,
        output: ByteWriteChannel,
    ) {
        val codec = hello.codecs.firstOrNull { it == Codec.JPEG || it in screen.codecs } ?: Codec.JPEG
        val list = displays.list().take(MAX_DISPLAYS).map { it.copy(name = it.name.take(MAX_DISPLAY_NAME_CHARS)) }
        val first = list.firstOrNull { it.primary } ?: list.firstOrNull()
        if (first == null) {
            log("no display to capture")
            return
        }
        val source = cursor?.takeIf { hello.wantCursor }
        val client = Client(socket, job, codec, hello.maxWidth, hello.maxHeight, source != null, first.id)
        coroutineScope {
            launch { write(client, output) }
            try {
                client.outbox.control(Wire.ok(codec, source != null))
                client.outbox.control(Wire.displays(first.id, list))
                if (source != null) feedCursor(client, source)
                join(scope, client)
                read(scope, client, input)
            } finally {
                releaseHeld(client)
                nonCancellable { leave(scope, client) }
                currentCoroutineContext().job.cancelChildren()
                client.outbox.close()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun CoroutineScope.feedCursor(client: Client, source: CursorSource) {
        var last = source.shape.value
        last?.let { client.outbox.shape(shapeMessage(it)) }
        launch {
            source.shape.collect { shape ->
                if (shape != null && shape !== last) {
                    last = shape
                    client.outbox.shape(shapeMessage(shape))
                }
            }
        }
        launch {
            client.display.flatMapLatest { source.positions(it) }.collect {
                client.outbox.cursor(Wire.cursorPos(it.x, it.y, it.visible))
            }
        }
    }

    private fun shapeMessage(shape: CursorImage) =
        Wire.cursorShape(CursorFormat.RGBA, shape.hotX, shape.hotY, shape.width, shape.height, shape.rgba)

    private suspend fun write(client: Client, output: ByteWriteChannel) {
        while (true) {
            for (message in client.outbox.next()) output.writeFully(message)
            output.flush()
        }
    }

    private suspend fun read(scope: CoroutineScope, client: Client, input: ByteReadChannel) {
        val header = ByteArray(HEADER_BYTES)
        var buffer = ByteArray(1 shl 12)
        while (true) {
            input.readFully(header)
            val type = header[0].toInt() and 0xFF
            val length = Wire.payloadLength(header)
            if (length < 0 || length > MAX_CLIENT_PAYLOAD) return
            if (buffer.size < length) buffer = ByteArray(length)
            input.readFully(buffer, 0, length)
            val message = Decode.client(type, buffer, length) ?: return
            if (!handle(scope, client, message)) return
        }
    }

    /** Returns false for a message that is not allowed after hello. */
    private suspend fun handle(scope: CoroutineScope, client: Client, message: ClientMessage): Boolean {
        when (message) {
            is ClientMessage.Hello -> return false
            is ClientMessage.PointerEvent -> pointer(client, message)
            is ClientMessage.ScrollEvent -> scroll(client, message)
            is ClientMessage.KeyEvent -> key(client, message)
            is ClientMessage.TextInput -> withContext(Dispatchers.IO) { input.text(message.text) }
            is ClientMessage.ClipSet -> withContext(Dispatchers.IO) { clipSet(client, message.text) }
            is ClientMessage.ClipEnable -> clipEnable(scope, client, message.on)
            ClientMessage.RequestKeyframe -> requestKeyframe(client)
            is ClientMessage.SelectDisplay -> selectDisplay(scope, client, message.id)
        }
        return true
    }

    private fun pointer(client: Client, message: ClientMessage.PointerEvent) {
        if (message.x.isFinite() && message.y.isFinite()) {
            input.pointerMove(client.display.value, message.x.coerceIn(0f, 1f), message.y.coerceIn(0f, 1f))
        }
        when (message.action) {
            Pointer.DOWN -> if (client.heldButtons.add(message.button)) input.button(message.button, true)
            Pointer.UP -> if (client.heldButtons.remove(message.button)) input.button(message.button, false)
        }
    }

    private fun scroll(client: Client, message: ClientMessage.ScrollEvent) {
        if (!message.dx.isFinite() || !message.dy.isFinite()) return
        if (abs(message.dx) > MAX_SCROLL_NOTCHES || abs(message.dy) > MAX_SCROLL_NOTCHES) return
        client.scrollX += message.dx
        client.scrollY += message.dy
        val x = client.scrollX.toInt()
        val y = client.scrollY.toInt()
        if (x == 0 && y == 0) return
        client.scrollX -= x
        client.scrollY -= y
        input.scroll(x, y)
    }

    private fun key(client: Client, message: ClientMessage.KeyEvent) {
        if (message.down) {
            client.heldKeys.add(message.keyCode)
            input.key(message.keyCode, true)
        } else if (client.heldKeys.remove(message.keyCode)) {
            input.key(message.keyCode, false)
        }
    }

    private fun releaseHeld(client: Client) {
        client.heldButtons.forEach { input.button(it, false) }
        client.heldButtons.clear()
        client.heldKeys.forEach { input.key(it, false) }
        client.heldKeys.clear()
    }

    private fun clipSet(client: Client, text: String) {
        val target = clipboard ?: return
        if (!client.clipboard || text.isEmpty()) return
        lastGiven = text
        lastClip = text
        target.write(text)
        val message = Wire.clip(text)
        clients.forEach { if (it !== client && it.clipboard) it.outbox.control(message) }
    }

    private suspend fun clipEnable(scope: CoroutineScope, client: Client, on: Boolean) {
        lock.withLock {
            client.clipboard = on
            updateClipboardWatch(scope)
            if (on) lastClip?.let { client.outbox.control(Wire.clip(it)) }
        }
    }

    private fun updateClipboardWatch(scope: CoroutineScope) {
        val source = clipboard ?: return
        val wanted = clients.any { it.clipboard }
        if (wanted && clipJob == null) {
            clipJob = scope.launch { source.text.collect { onClipboardChanged(it) } }
        } else if (!wanted && clipJob != null) {
            clipJob?.cancel()
            clipJob = null
            lastClip = null
            lastGiven = null
        }
    }

    private fun onClipboardChanged(text: String) {
        lastClip = text
        if (text == lastGiven) {
            lastGiven = null
            return
        }
        val message = Wire.clip(text)
        clients.forEach { if (it.clipboard) it.outbox.control(message) }
    }

    private suspend fun requestKeyframe(client: Client) {
        lock.withLock {
            val group = client.group ?: return
            if (client.codec == Codec.JPEG) {
                group.last?.let { client.outbox.offerFrame(group, it, true) }
            } else {
                screen.requestKeyframe(group.request)
            }
            Unit
        }
    }

    private suspend fun selectDisplay(scope: CoroutineScope, client: Client, id: Int) {
        val list = displays.list().take(MAX_DISPLAYS).map { it.copy(name = it.name.take(MAX_DISPLAY_NAME_CHARS)) }
        val target = list.firstOrNull { it.id == id } ?: return
        lock.withLock {
            detach(client)
            client.display.value = target.id
            client.outbox.control(Wire.displays(target.id, list))
            attach(scope, client)
        }
    }

    private suspend fun join(scope: CoroutineScope, client: Client) {
        lock.withLock {
            clients.add(client)
            attach(scope, client)
        }
    }

    private suspend fun leave(scope: CoroutineScope, client: Client) {
        lock.withLock {
            detach(client)
            clients.remove(client)
            updateClipboardWatch(scope)
        }
    }

    private fun attach(scope: CoroutineScope, client: Client) {
        val request = CaptureRequest(client.display.value, client.codec, client.maxWidth, client.maxHeight, !client.cursorChannel)
        val existing = groups[request]?.takeIf { it.job?.isCompleted != true }
        val group = existing ?: Group(request).also { groups[request] = it }
        group.clients.add(client)
        client.group = group
        if (existing == null) startCapture(scope, group)
        if (client.outbox.attach(group, group.last)) screen.requestKeyframe(request)
    }

    private fun detach(client: Client) {
        val group = client.group ?: return
        client.group = null
        client.outbox.detach()
        group.clients.remove(client)
        if (group.clients.isEmpty()) {
            if (groups[group.request] === group) groups.remove(group.request)
            group.job?.cancel()
        }
    }

    private fun startCapture(scope: CoroutineScope, group: Group) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                screen.frames(group.request).collect { frame ->
                    val message = Wire.frame(frame.keyframe, frame.ptsMicros, frame.data)
                    if (group.request.codec == Codec.JPEG) group.last = message
                    for (client in group.clients) {
                        if (client.outbox.offerFrame(group, message, frame.keyframe)) screen.requestKeyframe(group.request)
                    }
                }
                log("capture ended")
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                log("capture failed: ${e.message}")
            } finally {
                nonCancellable {
                    lock.withLock { if (groups[group.request] === group) groups.remove(group.request) }
                }
                group.clients.forEach { it.close() }
            }
        }
        group.job = job
        job.start()
    }
}
