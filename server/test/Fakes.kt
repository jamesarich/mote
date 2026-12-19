package dev.mote.server

import dev.mote.protocol.Decode
import dev.mote.protocol.DisplayInfo
import dev.mote.protocol.HEADER_BYTES
import dev.mote.protocol.HostMessage
import dev.mote.protocol.Wire
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

const val PIN = "123456"

/** Runs on real threads, so socket I/O and the server's deadlines use real time; the test itself is bounded. */
fun realTest(body: suspend CoroutineScope.() -> Unit) =
    runTest(timeout = 30.seconds) { withContext(Dispatchers.Default) { body() } }

suspend fun awaitUntil(condition: () -> Boolean) {
    withTimeout(5000) { while (!condition()) delay(10) }
}

class FakeScreen(override val codecs: List<Int> = emptyList()) : ScreenSource {
    private val channels = CopyOnWriteArrayList<Channel<EncodedFrame>>()
    val active = AtomicInteger()
    val keyframeRequests = AtomicInteger()
    val requests = CopyOnWriteArrayList<CaptureRequest>()

    override fun frames(request: CaptureRequest): Flow<EncodedFrame> = flow {
        val channel = Channel<EncodedFrame>(Channel.UNLIMITED)
        channels.add(channel)
        requests.add(request)
        active.incrementAndGet()
        try {
            for (frame in channel) emit(frame)
        } finally {
            channels.remove(channel)
            active.decrementAndGet()
        }
    }

    override fun requestKeyframe(request: CaptureRequest) {
        keyframeRequests.incrementAndGet()
    }

    fun emit(frame: EncodedFrame) = channels.forEach { val _ = it.trySend(frame) }

    fun fail() = channels.forEach { it.close(IllegalStateException("capture failed")) }
}

class FailingScreen : ScreenSource {
    override val codecs = emptyList<Int>()

    override fun frames(request: CaptureRequest): Flow<EncodedFrame> = flow { error("cannot capture") }

    override fun requestKeyframe(request: CaptureRequest) = Unit
}

object TwoDisplays : DisplayList {
    override fun list() = listOf(DisplayInfo(7, "Main", 1920, 1080, true), DisplayInfo(8, "Side", 1280, 720, false))
}

object FakeDisplays : DisplayList {
    override fun list() = listOf(DisplayInfo(7, "Main", 1920, 1080, true))
}

class FakeInput : InputSink {
    val events = CopyOnWriteArrayList<String>()

    override fun pointerMove(displayId: Int, x: Float, y: Float) {
        events.add("move $displayId $x $y")
    }

    override fun button(button: Int, down: Boolean) {
        events.add("button $button $down")
    }

    override fun scroll(dx: Int, dy: Int) {
        events.add("scroll $dx $dy")
    }

    override fun key(keyCode: Int, down: Boolean) {
        events.add("key $keyCode $down")
    }

    override fun text(text: String) {
        events.add("text $text")
    }
}

/** Reports every write as a change, as a real clipboard does. */
class FakeClipboard : HostClipboard {
    val changes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val written = CopyOnWriteArrayList<String>()

    override val text: Flow<String> = changes

    override fun write(text: String) {
        written.add(text)
        changes.tryEmit(text)
    }
}

suspend fun withServer(
    screen: ScreenSource = FakeScreen(),
    displays: DisplayList = FakeDisplays,
    input: FakeInput = FakeInput(),
    clipboard: HostClipboard? = null,
    cursor: CursorSource? = null,
    config: ServerConfig = ServerConfig(helloDeadlineMillis = 400, deniedDelayMillis = 0, maxAuthFailures = 3),
    block: suspend CoroutineScope.(port: Int) -> Unit,
) {
    val server = HostServer(PIN, screen, displays, input, clipboard, cursor, config)
    coroutineScope {
        val bound = CompletableDeferred<Int>()
        val job = launch { server.run("127.0.0.1", 0) { bound.complete(it) } }
        try {
            block(bound.await())
        } finally {
            job.cancelAndJoin()
        }
    }
}

class TestClient private constructor(private val selector: SelectorManager, private val socket: Socket) {
    private val input = socket.openReadChannel()
    private val output = socket.openWriteChannel(autoFlush = false)

    suspend fun send(bytes: ByteArray) {
        output.writeFully(bytes)
        output.flush()
    }

    /** The next message of the host, or null once the host closed the connection. */
    suspend fun read(): Pair<Int, HostMessage?>? = withTimeout(5000) {
        try {
            val header = ByteArray(HEADER_BYTES)
            input.readFully(header)
            val payload = ByteArray(Wire.payloadLength(header))
            input.readFully(payload)
            val type = header[0].toInt() and 0xFF
            type to Decode.host(type, payload)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** Skips messages until one of [type] arrives; null if the host closes first. */
    suspend fun readUntil(type: Int): HostMessage? {
        while (true) {
            val (kind, message) = read() ?: return null
            if (kind == type) return message
        }
    }

    fun close() {
        socket.close()
        selector.close()
    }

    companion object {
        suspend fun connect(port: Int): TestClient {
            val selector = SelectorManager(Dispatchers.Default)
            return TestClient(selector, aSocket(selector).tcp().connect("127.0.0.1", port))
        }

        suspend fun join(port: Int, hello: ByteArray = Wire.hello(PIN)): TestClient {
            val client = connect(port)
            client.send(hello)
            return client
        }
    }
}
