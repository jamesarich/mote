package dev.mote.host

import dev.mote.protocol.DEFAULT_PORT
import dev.mote.protocol.Pairing
import dev.mote.server.HostIdentity
import dev.mote.server.HostServer
import java.awt.GraphicsEnvironment
import java.io.File
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private fun fail(message: String): Nothing {
    System.err.println("mote host: $message")
    exitProcess(1)
}

/** Hosts this desktop for Mote clients. `pin` prints the address and PIN and exits. */
fun main(args: Array<String>) {
    val pin = Pin.load()
    val address = "${Pin.lanAddress()}:$DEFAULT_PORT"
    val identity = try {
        HostIdentity.load(File(Pin.file().parentFile, "identity.p12"))
    } catch (e: Exception) {
        fail("could not make or read the host key: ${e.message}")
    }
    val code = Pairing.code(pin, identity.fingerprint)
    if (args.firstOrNull() == "pin") {
        println("$address  pairing code $code")
        return
    }
    if (System.getenv("XDG_SESSION_TYPE") == "wayland") {
        fail("this is a Wayland session, which this host cannot capture or drive. Use an X11 session, or host-linux/mote.py on GNOME.")
    }
    if (GraphicsEnvironment.isHeadless()) {
        fail("there is no display to share (headless Java). Run it inside the desktop session you want to share.")
    }
    val displays = AwtDisplays()
    val clipboard = AwtClipboard()
    val server = HostServer(
        pin = pin,
        tls = identity.context,
        screen = AwtScreen(displays),
        displays = displays,
        input = AwtInput(displays, clipboard),
        clipboard = clipboard,
        log = { System.err.println("mote host: $it") },
    )
    println("listening on $address  pairing code $code")
    try {
        runBlocking(Dispatchers.Default) {
            launch(Dispatchers.IO) { advertise() }
            server.run("0.0.0.0", DEFAULT_PORT)
        }
    } catch (e: Exception) {
        fail("could not serve on port $DEFAULT_PORT: ${e.message}")
    }
}

/** Publishes `_mote._tcp` over mDNS until the host exits. */
private fun advertise() {
    try {
        val address = InetAddress.getByName(Pin.lanAddress())
        val name = InetAddress.getLocalHost().hostName.substringBefore('.')
        JmDNS.create(address, name).registerService(ServiceInfo.create("_mote._tcp.local.", name, DEFAULT_PORT, ""))
    } catch (e: Exception) {
        System.err.println("mote host: not advertising, clients need the address: ${e.message}")
    }
}
