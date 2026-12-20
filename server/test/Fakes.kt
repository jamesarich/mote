package dev.mote.server

import dev.mote.protocol.ClipContent
import dev.mote.protocol.Decode
import dev.mote.protocol.DisplayInfo
import dev.mote.protocol.HEADER_BYTES
import dev.mote.protocol.HostMessage
import dev.mote.protocol.Wire
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
    val changes = MutableSharedFlow<ClipContent>(extraBufferCapacity = 16)
    val written = CopyOnWriteArrayList<ClipContent>()

    override val content: Flow<ClipContent> = changes

    override fun write(content: ClipContent) {
        written.add(content)
        changes.tryEmit(content)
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
    val server = HostServer(PIN, testIdentity.context, screen, displays, input, clipboard, cursor, config)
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

/** One identity for every test server; making a key takes about a second. */
val testIdentity: HostIdentity by lazy {
    val folder = Files.createTempDirectory("mote-test").toFile()
    folder.deleteOnExit()
    HostIdentity.load(File(folder, "identity.p12").also { it.deleteOnExit() })
}

private val trustAnything = object : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

class TestClient private constructor(private val socket: SSLSocket) {
    private val input = DataInputStream(socket.inputStream)
    private val output = socket.outputStream

    /** The certificate the host presented, in DER. */
    val certificate: ByteArray = socket.session.peerCertificates.first().encoded

    suspend fun send(bytes: ByteArray) = withContext(Dispatchers.IO) {
        output.write(bytes)
        output.flush()
    }

    /** The next message of the host, or null once the host closed the connection. */
    suspend fun read(): Pair<Int, HostMessage?>? = withContext(Dispatchers.IO) {
        try {
            val header = ByteArray(HEADER_BYTES)
            input.readFully(header)
            val payload = ByteArray(Wire.payloadLength(header))
            input.readFully(payload)
            val type = header[0].toInt() and 0xFF
            type to Decode.host(type, payload)
        } catch (e: SocketTimeoutException) {
            throw AssertionError("the host sent nothing for 5 seconds", e)
        } catch (_: IOException) {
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

    fun close() = socket.close()

    companion object {
        /** A TLS connection that accepts any certificate; [protocol] is the only TLS version offered. */
        suspend fun connect(port: Int, protocol: String = "TLSv1.3"): TestClient = withContext(Dispatchers.IO) {
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(trustAnything), null)
            val socket = context.socketFactory.createSocket("127.0.0.1", port) as SSLSocket
            socket.enabledProtocols = arrayOf(protocol)
            socket.soTimeout = 5000
            try {
                socket.startHandshake()
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            TestClient(socket)
        }

        suspend fun join(port: Int, hello: ByteArray = Wire.hello(PIN)): TestClient {
            val client = connect(port)
            client.send(hello)
            return client
        }
    }
}
