@file:OptIn(BetaInteropApi::class)

package dev.mote.client

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.darwin.NSObject

/** The Mote hosts announcing themselves on the network, as they come and go. Collect it on the main thread. */
fun discoverHosts(): Flow<List<Found>> = callbackFlow {
    val seen = LinkedHashMap<String, Found>()
    // A service is only kept alive, and resolved, while something holds it.
    val services = HashMap<String, NSNetService>()

    val resolved = object : NSObject(), NSNetServiceDelegateProtocol {
        override fun netServiceDidResolveAddress(sender: NSNetService) {
            val host = sender.hostName ?: return
            val found = Found.of(sender.name, host, sender.port.toInt()) ?: return
            seen[sender.name] = found
            val _ = trySend(seen.values.toList())
        }
    }
    val browsing = object : NSObject(), NSNetServiceBrowserDelegateProtocol {
        @ObjCSignatureOverride
        override fun netServiceBrowser(browser: NSNetServiceBrowser, didFindService: NSNetService, moreComing: Boolean) {
            if (services.size >= MAX_FOUND && didFindService.name !in services) return
            services[didFindService.name] = didFindService
            didFindService.delegate = resolved
            didFindService.resolveWithTimeout(5.0)
        }

        @ObjCSignatureOverride
        override fun netServiceBrowser(browser: NSNetServiceBrowser, didRemoveService: NSNetService, moreComing: Boolean) {
            services.remove(didRemoveService.name)?.stop()
            seen.remove(didRemoveService.name)
            val _ = trySend(seen.values.toList())
        }
    }
    val browser = NSNetServiceBrowser()
    browser.delegate = browsing
    browser.searchForServicesOfType("_mote._tcp.", inDomain = "local.")
    awaitClose {
        // The delegates are held weakly by their owners, so they must stay reachable until here.
        if (browser.delegate === browsing) browser.delegate = null
        services.values.forEach { if (it.delegate === resolved) it.delegate = null }
        browser.stop()
        services.values.forEach { it.stop() }
    }
}
