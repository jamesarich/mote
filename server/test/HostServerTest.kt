package dev.mote.server

import dev.mote.protocol.ClipContent
import dev.mote.protocol.ClipKind
import dev.mote.protocol.Codec
import dev.mote.protocol.CursorFormat
import dev.mote.protocol.DisplayInfo
import dev.mote.protocol.HostMessage
import dev.mote.protocol.Keys
import dev.mote.protocol.MAX_CLIENT_PAYLOAD
import dev.mote.protocol.Msg
import dev.mote.protocol.Pairing
import dev.mote.protocol.Pointer
import dev.mote.protocol.Wire
import java.io.IOException
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Timings and message layouts are taken from PROTOCOL.md; the servers here run with short deadlines.
class HostServerTest {
    private fun frame(vararg data: Int, keyframe: Boolean = true) =
        EncodedFrame(keyframe, 1000, ByteArray(data.size) { data[it].toByte() })

    // PROTOCOL.md, Channel: every connection is TLS 1.3 from its first byte, and there is no unencrypted form.
    @Test
    fun anUnencryptedHelloIsNotAccepted() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen) { port ->
            val first = withContext(Dispatchers.IO) {
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 3000
                    socket.getOutputStream().write(Wire.hello(PIN))
                    socket.getOutputStream().flush()
                    try {
                        socket.getInputStream().read()
                    } catch (_: IOException) {
                        -1
                    }
                }
            }
            assertNotEquals(Msg.OK, first)
            assertEquals(0, screen.requests.size)
        }
    }

    @Test
    fun tls12IsRefused() = realTest {
        withServer { port ->
            assertFailsWith<IOException> { TestClient.connect(port, protocol = "TLSv1.2") }
        }
    }

    // PROTOCOL.md, Channel: the fingerprint is the SHA-256 of the certificate in DER.
    @Test
    fun theOfferedCertificateHasTheIdentitysFingerprint() = realTest {
        withServer { port ->
            val client = TestClient.connect(port)
            assertContentEquals(testIdentity.fingerprint, Pairing.fingerprint(client.certificate))
            client.close()
        }
    }

    @Test
    fun silentConnectionIsClosedAtTheHelloDeadline() = realTest {
        withServer { port ->
            val client = TestClient.connect(port)
            val started = System.nanoTime()
            assertNull(client.read())
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMillis in 300..3000, "closed after $elapsedMillis ms")
            client.close()
        }
    }

    @Test
    fun hellosArrivingByteByByteStillMeetTheAbsoluteDeadline() = realTest {
        withServer { port ->
            val client = TestClient.connect(port)
            val started = System.nanoTime()
            val sender = launch {
                try {
                    for (byte in Wire.hello(PIN)) {
                        client.send(byteArrayOf(byte))
                        delay(150)
                    }
                } catch (_: Exception) {
                }
            }
            assertNull(client.read())
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMillis < 1500, "closed after $elapsedMillis ms")
            sender.cancel()
            client.close()
        }
    }

    @Test
    fun wrongPinGetsDeniedOnlyAfterTheDelayThenTheHostCloses() = realTest {
        val config = ServerConfig(helloDeadlineMillis = 2000, deniedDelayMillis = 400, maxAuthFailures = 3)
        withServer(config = config) { port ->
            val client = TestClient.join(port, Wire.hello("000000"))
            val started = System.nanoTime()
            assertEquals(Msg.DENIED, client.read()?.first)
            val elapsedMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMillis >= 350, "denied after $elapsedMillis ms")
            assertNull(client.read())
            client.close()
        }
    }

    @Test
    fun failedPinsLockOutEveryHelloIncludingTheRightPin() = realTest {
        withServer { port ->
            suspend fun firstReply(pin: String): Int? {
                val client = TestClient.join(port, Wire.hello(pin))
                val reply = client.read()?.first
                client.close()
                return reply
            }
            assertEquals(Msg.OK, firstReply(PIN))
            assertEquals(Msg.OK, firstReply(PIN))
            assertEquals(Msg.DENIED, firstReply("000001"))
            assertEquals(Msg.DENIED, firstReply("000002"))
            assertEquals(Msg.OK, firstReply(PIN))
            assertEquals(Msg.DENIED, firstReply("000003"))
            assertEquals(Msg.DENIED, firstReply(PIN))
        }
    }

    @Test
    fun anythingButHelloFirstClosesTheConnectionUnread() = realTest {
        val input = FakeInput()
        withServer(input = input) { port ->
            val client = TestClient.join(port, Wire.pointer(Pointer.DOWN, Pointer.LEFT, 0.5f, 0.5f))
            assertNull(client.read())
            assertTrue(input.events.isEmpty(), "input before auth: ${input.events}")
            client.close()
        }
    }

    @Test
    fun payloadOverTheCapClosesTheConnectionWithoutReadingIt() = realTest {
        withServer { port ->
            val client = TestClient.join(port)
            assertNotNull(client.readUntil(Msg.OK))
            val tooLong = MAX_CLIENT_PAYLOAD + 1
            val header = Wire.message(Msg.TEXT)
            header[2] = (tooLong ushr 16).toByte()
            header[3] = (tooLong ushr 8).toByte()
            header[4] = tooLong.toByte()
            client.send(header)
            assertNull(client.readUntil(Msg.CLIP))
            client.close()
        }
    }

    @Test
    fun buttonsAndKeysStillDownAreReleasedWhenTheClientDisconnects() = realTest {
        val input = FakeInput()
        withServer(input = input) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            client.send(Wire.pointer(Pointer.DOWN, Pointer.RIGHT, 0.5f, 0.5f))
            client.send(Wire.key(true, Keys.A))
            client.send(Wire.key(false, Keys.A))
            client.send(Wire.key(true, Keys.TAB))
            awaitUntil { input.events.contains("key ${Keys.TAB} true") }
            client.close()
            awaitUntil { input.events.contains("button ${Pointer.RIGHT} false") && input.events.contains("key ${Keys.TAB} false") }
            assertEquals(1, input.events.count { it == "key ${Keys.A} false" })
        }
    }

    @Test
    fun captureRunsOnlyWhileAClientIsConnected() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen) { port ->
            assertEquals(0, screen.active.get())
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            awaitUntil { screen.active.get() == 1 }
            client.close()
            awaitUntil { screen.active.get() == 0 }
        }
    }

    @Test
    fun aNewClientGetsTheLatestFrameWithoutAnotherCapture() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen) { port ->
            val first = TestClient.join(port)
            first.readUntil(Msg.OK)
            awaitUntil { screen.active.get() == 1 }
            screen.emit(frame(1, 2, 3))
            assertEquals(HostMessage.Frame(true, 1000, byteArrayOf(1, 2, 3)), first.readUntil(Msg.FRAME))

            val second = TestClient.join(port)
            assertEquals(HostMessage.Frame(true, 1000, byteArrayOf(1, 2, 3)), second.readUntil(Msg.FRAME))
            first.close()
            second.close()
        }
    }

    @Test
    fun displaysFollowOkBeforeAnyVideo() = realTest {
        withServer { port ->
            val client = TestClient.join(port)
            assertEquals(Msg.OK, client.read()?.first)
            assertEquals(Msg.DISPLAYS, client.read()?.first)
            client.close()
        }
    }

    @Test
    fun codecIsTheFirstOneTheClientListsThatTheHostCanEncode() = realTest {
        val screen = FakeScreen(codecs = listOf(Codec.H264))
        withServer(screen = screen) { port ->
            val both = TestClient.join(port, Wire.hello(PIN, listOf(Codec.HEVC, Codec.H264, Codec.JPEG)))
            assertEquals(HostMessage.Ok(Codec.H264, false), both.readUntil(Msg.OK))
            both.close()

            val none = TestClient.join(port, Wire.hello(PIN, listOf(Codec.HEVC)))
            assertEquals(HostMessage.Ok(Codec.JPEG, false), none.readUntil(Msg.OK))
            none.close()
        }
    }

    @Test
    fun cursorChannelNeedsBothTheRequestAndASource() = realTest {
        withServer { port ->
            val asked = TestClient.join(port, Wire.hello(PIN, wantCursor = true))
            assertEquals(HostMessage.Ok(Codec.JPEG, false), asked.readUntil(Msg.OK))
            asked.close()
        }
        val source = object : CursorSource {
            override val shape = MutableStateFlow<CursorImage?>(null)

            override fun positions(displayId: Int) = emptyFlow<CursorPosition>()
        }
        withServer(cursor = source) { port ->
            val asked = TestClient.join(port, Wire.hello(PIN, wantCursor = true))
            assertEquals(HostMessage.Ok(Codec.JPEG, true), asked.readUntil(Msg.OK))
            asked.close()
            val notAsked = TestClient.join(port)
            assertEquals(HostMessage.Ok(Codec.JPEG, false), notAsked.readUntil(Msg.OK))
            notAsked.close()
        }
    }

    @Test
    fun aClipboardTheClientJustSetIsNotSentBack() = realTest {
        val clipboard = FakeClipboard()
        withServer(clipboard = clipboard) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            client.send(Wire.clipEnable(true))
            awaitUntil { clipboard.changes.subscriptionCount.value == 1 }
            client.send(Wire.clipSet(ClipContent.text("from client")))
            awaitUntil { clipboard.written.contains(ClipContent.text("from client")) }
            clipboard.changes.emit(ClipContent.text("from host"))
            assertEquals(HostMessage.Clip(ClipContent.text("from host")), client.readUntil(Msg.CLIP))
            client.close()
        }
    }

    // PROTOCOL.md: a clipSet payload may be up to 8388609 bytes though every other message stops at 65536,
    // and an image goes both ways as the kind it was sent as.
    @Test
    fun aClipboardImageLargerThanOtherMessagesGoesBothWays() = realTest {
        val clipboard = FakeClipboard()
        withServer(clipboard = clipboard) { port ->
            val client = TestClient.join(port)
            assertNotNull(client.readUntil(Msg.OK))
            client.send(Wire.clipEnable(true))
            awaitUntil { clipboard.changes.subscriptionCount.value == 1 }
            val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            val image = ClipContent(ClipKind.PNG, signature.copyOf(MAX_CLIENT_PAYLOAD * 2))
            client.send(Wire.clipSet(image))
            awaitUntil { clipboard.written.contains(image) }
            val fromHost = ClipContent(ClipKind.JPEG, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1))
            clipboard.changes.emit(fromHost)
            assertEquals(HostMessage.Clip(fromHost), client.readUntil(Msg.CLIP))
            client.close()
        }
    }

    // PROTOCOL.md, Timing: a pong carries the ping's number and the host's clock when it answered.
    @Test
    fun aPingIsAnsweredWithItsNumberAndTheHostClock() = realTest {
        withServer { port ->
            val client = TestClient.join(port)
            assertNotNull(client.readUntil(Msg.OK))
            val before = System.nanoTime() / 1000
            client.send(Wire.ping(42))
            val pong = client.readUntil(Msg.PONG) as HostMessage.Pong
            assertEquals(42, pong.sent)
            assertTrue(pong.hostMicros in before..System.nanoTime() / 1000)
            client.close()
        }
    }

    @Test
    fun clipboardIsIgnoredUnlessTheClientEnabledIt() = realTest {
        val clipboard = FakeClipboard()
        withServer(clipboard = clipboard) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            client.send(Wire.clipSet(ClipContent.text("ignored")))
            client.send(Wire.clipEnable(true))
            awaitUntil { clipboard.changes.subscriptionCount.value == 1 }
            assertTrue(clipboard.written.isEmpty())
            client.close()
        }
    }

    @Test
    fun aFailedCaptureClosesTheClient() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            awaitUntil { screen.active.get() == 1 }
            screen.fail()
            assertNull(client.readUntil(Msg.FRAME))
            client.close()
        }
    }

    @Test
    fun jpegIsAlwaysEncodableSoItWinsWhenTheClientListsItFirst() = realTest {
        val screen = FakeScreen(codecs = listOf(Codec.H264))
        withServer(screen = screen) { port ->
            val client = TestClient.join(port, Wire.hello(PIN, listOf(Codec.JPEG, Codec.H264)))
            assertEquals(HostMessage.Ok(Codec.JPEG, false), client.readUntil(Msg.OK))
            client.close()
        }
    }

    @Test
    fun aCaptureThatCannotStartClosesTheClient() = realTest {
        withServer(screen = FailingScreen()) { port ->
            val client = TestClient.join(port)
            assertNull(client.readUntil(Msg.FRAME))
            client.close()
        }
    }

    private class StaticCursor : CursorSource {
        override val shape = MutableStateFlow<CursorImage?>(CursorImage(0, 0, 1, 1, byteArrayOf(1, 2, 3, 4)))

        override fun positions(displayId: Int) = emptyFlow<CursorPosition>()
    }

    @Test
    fun cursorChannelSendsOkThenDisplaysThenTheShapeBeforeVideo() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen, cursor = StaticCursor()) { port ->
            val client = TestClient.join(port, Wire.hello(PIN, wantCursor = true))
            assertEquals(Msg.OK, client.read()?.first)
            assertEquals(Msg.DISPLAYS, client.read()?.first)
            assertEquals(HostMessage.CursorShape(CursorFormat.RGBA, 0, 0, 1, 1, byteArrayOf(1, 2, 3, 4)), client.read()?.second)
            awaitUntil { screen.active.get() == 1 }
            assertEquals(false, screen.requests.single().drawCursor)
            client.close()
        }
    }

    @Test
    fun aCursorChannelClientThatSendsAMalformedMessageIsDisconnected() = realTest {
        withServer(screen = FakeScreen(), cursor = StaticCursor()) { port ->
            val client = TestClient.join(port, Wire.hello(PIN, wantCursor = true))
            assertNotNull(client.readUntil(Msg.OK))
            client.send(Wire.message(0xEE))
            assertNull(client.readUntil(Msg.CLIP))
            client.close()
        }
    }

    @Test
    fun selectingADisplayAnswersWithDisplaysAndMovesCaptureToIt() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen, displays = TwoDisplays) { port ->
            val client = TestClient.join(port)
            val list = listOf(DisplayInfo(7, "Main", 1920, 1080, true), DisplayInfo(8, "Side", 1280, 720, false))
            assertEquals(HostMessage.Displays(7, list), client.readUntil(Msg.DISPLAYS))
            awaitUntil { screen.requests.size == 1 }
            client.send(Wire.selectDisplay(8))
            assertEquals(HostMessage.Displays(8, list), client.readUntil(Msg.DISPLAYS))
            awaitUntil { screen.requests.size == 2 && screen.active.get() == 1 }
            assertEquals(8, screen.requests.last().displayId)
            client.close()
        }
    }

    @Test
    fun requestKeyframeReachesTheEncoderOfAVideoClient() = realTest {
        val screen = FakeScreen(codecs = listOf(Codec.H264))
        withServer(screen = screen) { port ->
            val client = TestClient.join(port, Wire.hello(PIN, listOf(Codec.H264)))
            client.readUntil(Msg.OK)
            awaitUntil { screen.keyframeRequests.get() == 1 }
            client.send(Wire.requestKeyframe())
            awaitUntil { screen.keyframeRequests.get() == 2 }
            client.close()
        }
    }

    @Test
    fun requestKeyframeResendsTheLatestJpegWithoutTouchingTheEncoder() = realTest {
        val screen = FakeScreen()
        withServer(screen = screen) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            awaitUntil { screen.active.get() == 1 }
            screen.emit(frame(5))
            assertEquals(HostMessage.Frame(true, 1000, byteArrayOf(5)), client.readUntil(Msg.FRAME))
            client.send(Wire.requestKeyframe())
            assertEquals(HostMessage.Frame(true, 1000, byteArrayOf(5)), client.readUntil(Msg.FRAME))
            assertEquals(0, screen.keyframeRequests.get())
            client.close()
        }
    }

    @Test
    fun scrollAccumulatesIntoWholeNotchesAndIgnoresOversizedDeltas() = realTest {
        val input = FakeInput()
        withServer(input = input) { port ->
            val client = TestClient.join(port)
            client.readUntil(Msg.OK)
            client.send(Wire.scroll(0f, 0.6f))
            client.send(Wire.scroll(0f, 0.6f))
            client.send(Wire.scroll(0f, 0.6f))
            client.send(Wire.scroll(0f, 101f))
            client.send(Wire.key(true, Keys.A))
            awaitUntil { input.events.contains("key ${Keys.A} true") }
            assertEquals(listOf("scroll 0 1"), input.events.filter { it.startsWith("scroll") })
            client.close()
        }
    }
}
