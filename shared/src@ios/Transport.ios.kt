@file:OptIn(ExperimentalForeignApi::class)

package dev.mote.client

import kotlin.concurrent.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Network.NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_create
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_tcp_options_set_enable_keepalive
import platform.Network.nw_tcp_options_set_no_delay
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateRef
import platform.Security.SecTrustCopyCertificateChain
import platform.Security.sec_protocol_options_set_min_tls_protocol_version
import platform.Security.sec_protocol_options_set_verify_block
import platform.Security.sec_trust_copy_ref
import platform.Security.sec_trust_t
import platform.Security.tls_protocol_version_TLSv13
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_get_size
import platform.darwin.dispatch_queue_create
import platform.posix.memcpy

private class ConnectionError(what: String) : Exception(what)

private class NetworkTransport(private val connection: nw_connection_t, override val certificate: ByteArray) : Transport {
    // The minimum the connection was opened with; the cipher is not read back.
    override val security: String = "TLSv1.3"

    override suspend fun readFully(into: ByteArray, length: Int) {
        if (length == 0) return
        suspendCancellableCoroutine { waiting ->
            nw_connection_receive(connection, length.toUInt(), length.toUInt()) { content, _, _, _ ->
                val size = content?.let { dispatch_data_get_size(it).toInt() } ?: 0
                if (content == null || size != length) {
                    if (waiting.isActive) waiting.resumeWithException(ConnectionError("the connection ended"))
                } else {
                    into.usePinned { pinned ->
                        dispatch_data_apply(content) { _, offset, buffer, count ->
                            memcpy(pinned.addressOf(offset.toInt()), buffer, count)
                            true
                        }
                    }
                    if (waiting.isActive) waiting.resume(Unit)
                }
            }
        }
    }

    override suspend fun write(messages: List<ByteArray>) {
        val bytes = if (messages.size == 1) messages[0] else messages.reduce(ByteArray::plus)
        if (bytes.isEmpty()) return
        // With no destructor the data is copied, so the array need not outlive this call.
        val data = bytes.usePinned { dispatch_data_create(it.addressOf(0), bytes.size.toULong(), null, null) }
        suspendCancellableCoroutine { waiting ->
            nw_connection_send(connection, data, NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT, true) { error ->
                if (!waiting.isActive) return@nw_connection_send
                if (error == null) waiting.resume(Unit) else waiting.resumeWithException(ConnectionError("the connection ended"))
            }
        }
    }

    override fun close() = nw_connection_cancel(connection)
}

/** The first certificate of [trust], the host's own, in DER. */
private fun leaf(trust: sec_trust_t): ByteArray? {
    val reference = sec_trust_copy_ref(trust) ?: return null
    try {
        val chain = SecTrustCopyCertificateChain(reference) ?: return null
        try {
            val certificate: SecCertificateRef = CFArrayGetValueAtIndex(chain, 0)?.reinterpret() ?: return null
            val data = SecCertificateCopyData(certificate) ?: return null
            try {
                val length = CFDataGetLength(data).toInt()
                val bytes = ByteArray(length)
                if (length > 0) bytes.usePinned { memcpy(it.addressOf(0), CFDataGetBytePtr(data), length.toULong()) }
                return bytes
            } finally {
                CFRelease(data)
            }
        } finally {
            CFRelease(chain)
        }
    } finally {
        CFRelease(reference)
    }
}

internal actual suspend fun openTransport(host: String, port: Int, timeoutMillis: Long): Transport {
    val queue = dispatch_queue_create("dev.mote.link", null)
    val offered = AtomicReference<ByteArray?>(null)
    val parameters = nw_parameters_create_secure_tcp(
        { options ->
            val security = nw_tls_copy_sec_protocol_options(options)
            sec_protocol_options_set_min_tls_protocol_version(security, tls_protocol_version_TLSv13)
            // The host's certificate is self-signed; the pairing rules in trust() decide about it afterwards.
            sec_protocol_options_set_verify_block(
                security,
                { _, trust, complete ->
                    val certificate = leaf(trust)
                    offered.value = certificate
                    complete?.invoke(certificate != null)
                },
                queue,
            )
        },
        { options ->
            nw_tcp_options_set_no_delay(options, true)
            nw_tcp_options_set_enable_keepalive(options, true)
        },
    )
    val connection = nw_connection_create(nw_endpoint_create_host(host, port.toString()), parameters)
    nw_connection_set_queue(connection, queue)
    try {
        withTimeout(timeoutMillis) {
            suspendCancellableCoroutine { waiting ->
                nw_connection_set_state_changed_handler(connection) { state, _ ->
                    if (!waiting.isActive) return@nw_connection_set_state_changed_handler
                    when (state) {
                        nw_connection_state_ready -> waiting.resume(Unit)
                        // Waiting is where a refused or unroutable connection sits.
                        nw_connection_state_waiting, nw_connection_state_failed, nw_connection_state_cancelled ->
                            waiting.resumeWithException(ConnectionError("could not connect"))
                        else -> {}
                    }
                }
                nw_connection_start(connection)
            }
        }
        return NetworkTransport(connection, offered.value ?: throw ConnectionError("the host offered no certificate"))
    } catch (e: Throwable) {
        nw_connection_cancel(connection)
        throw e
    }
}
