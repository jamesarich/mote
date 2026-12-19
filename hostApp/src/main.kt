package dev.mote.host

import dev.mote.protocol.DEFAULT_PORT
import dev.mote.server.HostServer
import java.awt.GraphicsEnvironment
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

private fun fail(message: String): Nothing {
    System.err.println("mote host: $message")
    exitProcess(1)
}

/** Hosts this desktop for Mote clients. `pin` prints the address and PIN and exits. */
fun main(args: Array<String>) {
    if (System.getenv("XDG_SESSION_TYPE") == "wayland") {
        fail("this is a Wayland session, which this host cannot capture or drive. Use an X11 session, or host-linux/mote.py on GNOME.")
    }
    if (GraphicsEnvironment.isHeadless()) {
        fail("there is no display to share (headless Java). Run it inside the desktop session you want to share.")
    }
    val pin = Pin.load()
    val address = "${Pin.lanAddress()}:$DEFAULT_PORT"
    if (args.firstOrNull() == "pin") {
        println("$address  PIN $pin")
        return
    }
    val displays = AwtDisplays()
    val clipboard = AwtClipboard()
    val server = HostServer(
        pin = pin,
        screen = AwtScreen(displays),
        displays = displays,
        input = AwtInput(displays, clipboard),
        clipboard = clipboard,
        log = { System.err.println("mote host: $it") },
    )
    println("listening on $address  PIN $pin")
    try {
        runBlocking(Dispatchers.Default) { server.run("0.0.0.0", DEFAULT_PORT) }
    } catch (e: Exception) {
        fail("could not serve on port $DEFAULT_PORT: ${e.message}")
    }
}
