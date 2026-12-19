package dev.mote.protocol

internal fun putU16(into: ByteArray, at: Int, value: Int) {
    into[at] = (value ushr 8).toByte()
    into[at + 1] = value.toByte()
}

internal fun putInt(into: ByteArray, at: Int, value: Int) {
    into[at] = (value ushr 24).toByte()
    into[at + 1] = (value ushr 16).toByte()
    into[at + 2] = (value ushr 8).toByte()
    into[at + 3] = value.toByte()
}

internal fun putLong(into: ByteArray, at: Int, value: Long) {
    putInt(into, at, (value ushr 32).toInt())
    putInt(into, at + 4, value.toInt())
}

internal fun getU8(from: ByteArray, at: Int): Int = from[at].toInt() and 0xFF

internal fun getU16(from: ByteArray, at: Int): Int = (getU8(from, at) shl 8) or getU8(from, at + 1)

internal fun getInt(from: ByteArray, at: Int): Int =
    (getU8(from, at) shl 24) or (getU8(from, at + 1) shl 16) or (getU8(from, at + 2) shl 8) or getU8(from, at + 3)

internal fun getLong(from: ByteArray, at: Int): Long =
    (getInt(from, at).toLong() shl 32) or (getInt(from, at + 4).toLong() and 0xFFFFFFFFL)

internal fun getFloat(from: ByteArray, at: Int): Float = Float.fromBits(getInt(from, at))
