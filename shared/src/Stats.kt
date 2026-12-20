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

fun codecName(codec: Int): String = when (codec) {
    Codec.H264 -> "H.264"
    Codec.HEVC -> "HEVC"
    else -> "JPEG"
}

/** [kilobits] as megabits with one decimal, such as 2.4. */
fun megabits(kilobits: Int): String = "${kilobits / 1000}.${kilobits % 1000 / 100}"
