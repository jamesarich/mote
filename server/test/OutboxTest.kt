package dev.mote.server

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

// The drop rule of PROTOCOL.md: jpeg sends the newest frame; video drops until the next keyframe and forces one.
class OutboxTest {
    private val source = Any()

    private fun message(value: Int) = byteArrayOf(value.toByte())

    @Test
    fun jpegKeepsOnlyTheNewestFrame() = runTest {
        val outbox = Outbox(video = false)
        outbox.attach(source, null)
        outbox.offerFrame(source, message(1), true)
        outbox.offerFrame(source, message(2), true)
        outbox.offerFrame(source, message(3), true)
        assertContentEquals(listOf(3), outbox.next().map { it[0].toInt() })
    }

    @Test
    fun videoWaitsForAKeyframeBeforeTheFirstDelta() = runTest {
        val outbox = Outbox(video = true)
        assertTrue(outbox.attach(source, null))
        assertFalse(outbox.offerFrame(source, message(1), false))
        outbox.offerFrame(source, message(2), true)
        outbox.offerFrame(source, message(3), false)
        assertEquals(listOf(2, 3), outbox.next().map { it[0].toInt() })
    }

    @Test
    fun aClientThatFallsBehindSkipsToTheNextKeyframeAndTheEncoderIsAsked() = runTest {
        val outbox = Outbox(video = true)
        outbox.attach(source, null)
        outbox.offerFrame(source, message(1), true)
        val asked = List(Outbox.MAX_PENDING_FRAMES) { outbox.offerFrame(source, message(10 + it), false) }
        assertEquals(List(Outbox.MAX_PENDING_FRAMES - 1) { false } + true, asked)
        assertFalse(outbox.offerFrame(source, message(20), false))
        outbox.offerFrame(source, message(30), true)
        outbox.offerFrame(source, message(31), false)
        assertEquals(listOf(30, 31), outbox.next().map { it[0].toInt() })
    }

    @Test
    fun framesFromAnotherSourceAreIgnoredAfterASwitch() = runTest {
        val outbox = Outbox(video = false)
        outbox.attach(source, null)
        outbox.detach()
        outbox.offerFrame(source, message(1), true)
        outbox.control(message(9))
        assertEquals(listOf(9), outbox.next().map { it[0].toInt() })
    }

    @Test
    fun aStillWaitingVideoClientAsksAgainOnlyAfterTheRetryInterval() = runTest {
        var time = 0L
        val outbox = Outbox(video = true, now = { time })
        outbox.attach(source, null)
        time += Outbox.KEYFRAME_RETRY_NANOS - 1
        assertFalse(outbox.offerFrame(source, message(1), false))
        time += 1
        assertTrue(outbox.offerFrame(source, message(2), false))
        assertFalse(outbox.offerFrame(source, message(3), false))
    }

    @Test
    fun onlyTheLatestCursorShapeIsKeptAndItFollowsControlMessages() = runTest {
        val outbox = Outbox(video = false)
        outbox.shape(message(1))
        outbox.control(message(2))
        outbox.shape(message(3))
        assertEquals(listOf(2, 3), outbox.next().map { it[0].toInt() })
    }

    @Test
    fun controlMessagesPastTheCapCloseTheClientInsteadOfQueueing() = runTest {
        var overflowed = 0
        val outbox = Outbox(video = false, maxControlBytes = 3, onOverflow = { overflowed++ })
        outbox.control(byteArrayOf(1, 2))
        outbox.control(byteArrayOf(3))
        assertEquals(0, overflowed)
        outbox.control(byteArrayOf(4))
        assertEquals(1, overflowed)
        assertEquals(listOf(1, 3), outbox.next().map { it[0].toInt() })
    }
}
