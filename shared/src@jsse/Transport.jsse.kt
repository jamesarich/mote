package dev.mote.client

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// The host's certificate is self-signed; the pairing rules in trust() decide about it, not a certificate authority.
private object AnyCertificate : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private class JsseTransport(private val socket: Socket, tls: SSLSocket) : Transport {
    private val input = DataInputStream(BufferedInputStream(tls.inputStream, 1 shl 16))
    private val output = tls.outputStream

    override val certificate: ByteArray = tls.session.peerCertificates.first().encoded

    override val security: String = "${tls.session.protocol} ${tls.session.cipherSuite}"

    override suspend fun readFully(into: ByteArray, length: Int) = withContext(Dispatchers.IO) { input.readFully(into, 0, length) }

    override suspend fun write(messages: List<ByteArray>) = withContext(Dispatchers.IO) {
        // One write is one TLS record, so the messages go out together.
        output.write(if (messages.size == 1) messages[0] else messages.reduce(ByteArray::plus))
        output.flush()
    }

    override fun close() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }
}

internal actual suspend fun openTransport(host: String, port: Int, timeoutMillis: Long): Transport = withContext(Dispatchers.IO) {
    val socket = Socket()
    try {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.connect(InetSocketAddress(host, port), timeoutMillis.toInt())
        socket.soTimeout = timeoutMillis.toInt()
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(AnyCertificate), null)
        val tls = context.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.startHandshake()
        socket.soTimeout = 0
        // A link closed during the handshake has nobody left to close this.
        currentCoroutineContext().ensureActive()
        JsseTransport(socket, tls)
    } catch (e: Throwable) {
        socket.close()
        throw e
    }
}
