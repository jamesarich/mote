package dev.mote.client

import dev.mote.protocol.Codec

/** What a connection has received so far. */
data class Counters(val frames: Long, val keyframes: Long, val bytes: Long)

data class Rates(val framesPerSecond: Int, val kilobitsPerSecond: Int)

/** The rates between two readings taken [millis] apart. */
fun rates(before: Counters, after: Counters, millis: Long): Rates {
    if (millis <= 0) return Rates(0, 0)
    val frames = ((after.frames - before.frames) * 1000 + millis / 2) / millis
    // Bits per millisecond are kilobits per second.
    val kilobits = (after.bytes - before.bytes) * 8 / millis
    return Rates(frames.toInt(), kilobits.toInt())
}

/** [roundTripMicros] to the host and back, and [leadMicros], how far the host's clock is ahead of this device's. */
data class Timing(val roundTripMicros: Long, val leadMicros: Long)

/** PROTOCOL.md, Timing: from a ping sent at [sent] whose pong, stamped [hostMicros], arrived at [received]. */
fun timing(sent: Long, received: Long, hostMicros: Long): Timing = Timing(received - sent, hostMicros - (sent + received) / 2)

/** How old a frame stamped [pts] is at [now] on this device's clock. */
fun frameAge(now: Long, timing: Timing, pts: Long): Long = now + timing.leadMicros - pts

fun codecName(codec: Int): String = when (codec) {
    Codec.H264 -> "H.264"
    Codec.HEVC -> "HEVC"
    else -> "JPEG"
}

/** [micros] as milliseconds with one decimal, such as 3.2; a negative time shows as 0.0. */
fun millis(micros: Long): String = maxOf(micros, 0).let { "${it / 1000}.${it % 1000 / 100}" }

/** [kilobits] as megabits with one decimal, such as 2.4. */
fun megabits(kilobits: Int): String = "${kilobits / 1000}.${kilobits % 1000 / 100}"
