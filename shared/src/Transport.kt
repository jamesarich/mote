package dev.mote.client

import dev.mote.protocol.Pairing

/**
 * A TLS 1.3 connection to a host. Opening one accepts whatever certificate the host offers; [trust] decides
 * from [certificate] whether anything may be sent.
 */
internal interface Transport {
    /** The host's certificate in DER. */
    val certificate: ByteArray

    /** The negotiated protocol and cipher, for display. */
    val security: String

    suspend fun readFully(into: ByteArray, length: Int)

    /** Writes [messages] in order and flushes. */
    suspend fun write(messages: List<ByteArray>)

    /** Ends the connection and any read or write that is waiting on it. */
    fun close()
}

/** Connects within [timeoutMillis], or throws. */
internal expect suspend fun openTransport(host: String, port: Int, timeoutMillis: Long): Transport

internal enum class Trust { Pair, Known, WrongCode, HostChanged }

/**
 * The pairing rules of PROTOCOL.md: a host whose fingerprint is [kept] must offer that certificate again, and a
 * new host must offer the certificate the typed pairing [code] was made for.
 */
internal fun trust(code: String, kept: String, certificate: ByteArray): Trust {
    val offered = Pairing.fingerprint(certificate)
    return when {
        kept.isNotEmpty() -> if (kept == hex(offered)) Trust.Known else Trust.HostChanged
        Pairing.matches(code, offered) -> Trust.Pair
        else -> Trust.WrongCode
    }
}

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
