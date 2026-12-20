package dev.mote.client

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private const val SERVICE = "_mote._tcp"

/** The Mote hosts announcing themselves on the network, as they come and go. */
fun discoverHosts(context: Context): Flow<List<Found>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val seen = LinkedHashMap<String, Found>()
    val watches = HashMap<String, NsdManager.ServiceInfoCallback>()

    fun publish() {
        val _ = trySend(synchronized(seen) { seen.values.toList() })
    }

    fun forget(name: String) {
        synchronized(seen) { seen.remove(name) }
        watches.remove(name)?.let {
            try {
                nsd.unregisterServiceInfoCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        publish()
    }

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(service: NsdServiceInfo) {
            val name = service.serviceName
            if (name in watches || watches.size >= MAX_FOUND) return
            val watch = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(info: NsdServiceInfo) {
                    val address = info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress ?: return
                    val found = Found.of(name, address, info.port) ?: return
                    synchronized(seen) { seen[name] = found }
                    publish()
                }

                override fun onServiceLost() = forget(name)

                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            watches[name] = watch
            nsd.registerServiceInfoCallback(service, context.mainExecutor, watch)
        }

        override fun onServiceLost(service: NsdServiceInfo) = forget(service.serviceName)

        override fun onDiscoveryStarted(serviceType: String) = Unit

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
    }
    nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, null as android.net.Network?, context.mainExecutor, listener)
    awaitClose {
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: IllegalArgumentException) {
        }
        watches.values.forEach {
            try {
                nsd.unregisterServiceInfoCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
