package dev.mote.client

import java.net.DatagramSocket
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

private const val SERVICE = "_mote._tcp.local."

// The address of the interface that reaches the network; no packet is sent.
private fun lanAddress(): InetAddress = DatagramSocket().use {
    it.connect(InetAddress.getByName("192.0.2.1"), 9)
    it.localAddress
}

/** The Mote hosts announcing themselves on the network, as they come and go. Empty where mDNS is not available. */
fun discoverHosts(): Flow<List<Found>> = callbackFlow {
    val seen = LinkedHashMap<String, Found>()
    val mdns = try {
        JmDNS.create(lanAddress())
    } catch (_: Exception) {
        null
    }
    mdns?.addServiceListener(
        SERVICE,
        object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) = mdns.requestServiceInfo(event.type, event.name)

            override fun serviceRemoved(event: ServiceEvent) {
                synchronized(seen) { seen.remove(event.name) }
                val _ = trySend(synchronized(seen) { seen.values.toList() })
            }

            override fun serviceResolved(event: ServiceEvent) {
                val address = event.info.inet4Addresses.firstOrNull()?.hostAddress ?: return
                val found = Found.of(event.name, address, event.info.port) ?: return
                val _ = trySend(synchronized(seen) {
                    if (seen.size < MAX_FOUND || event.name in seen) seen[event.name] = found
                    seen.values.toList()
                })
            }
        },
    )
    awaitClose { mdns?.close() }
}.flowOn(Dispatchers.IO)
