package dev.mote.host

import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom

/** The 6 digit PIN at `<user config directory>/mote/pin`, the file the Linux host uses; created on first run. */
object Pin {
    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    fun file(): File {
        val windows = System.getProperty("os.name").startsWith("Windows")
        val configured = if (windows) System.getenv("APPDATA") else System.getenv("XDG_CONFIG_HOME")
        val base = configured?.takeIf { it.isNotEmpty() } ?: File(System.getProperty("user.home"), ".config").path
        return File(File(base, "mote"), "pin")
    }

    fun load(): String {
        val file = file()
        if (file.isFile) {
            val pin = file.readText().trim()
            if (pin.length == 6 && pin.all { it in '0'..'9' }) return pin
        }
        val pin = "%06d".format(SecureRandom().nextInt(1_000_000))
        val path = file.toPath()
        if (posix) {
            Files.createDirectories(path.parent, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            Files.deleteIfExists(path)
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createDirectories(path.parent)
        }
        file.writeText(pin + "\n")
        return pin
    }

    /** The address of the interface that reaches the LAN; no packet is sent. */
    fun lanAddress(): String = try {
        DatagramSocket().use {
            it.connect(InetAddress.getByName("192.0.2.1"), 9)
            it.localAddress.hostAddress
        }
    } catch (_: Exception) {
        "?"
    }
}
