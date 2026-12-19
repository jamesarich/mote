package dev.mote.server

import dev.mote.protocol.Pairing
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** A host's TLS key and certificate, and the [fingerprint] clients keep. See PROTOCOL.md, Channel. */
class HostIdentity private constructor(val context: SSLContext, val fingerprint: ByteArray) {
    companion object {
        private const val ALIAS = "mote"

        // The file's permissions protect the key; the keystore format only insists on a password.
        private val PASSWORD = "motehost".toCharArray()

        /** Reads the identity kept in [file], making the key and certificate there on first use. */
        fun load(file: File): HostIdentity {
            if (!file.isFile) create(file)
            val store = KeyStore.getInstance("PKCS12")
            file.inputStream().use { store.load(it, PASSWORD) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, PASSWORD)
            val context = SSLContext.getInstance("TLS")
            context.init(keys.keyManagers, null, null)
            return HostIdentity(context, Pairing.fingerprint(store.getCertificate(ALIAS).encoded))
        }

        private fun create(file: File) {
            val folder = file.absoluteFile.parentFile
            val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()
            if (posix) {
                Files.createDirectories(folder.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            } else {
                Files.createDirectories(folder.toPath())
            }
            val keytool = File(File(System.getProperty("java.home"), "bin"), "keytool").path
            val made = ProcessBuilder(
                keytool, "-genkeypair", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "2048", "-validity", "36500",
                "-dname", "CN=Mote host", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", String(PASSWORD),
            ).redirectErrorStream(true).start()
            val output = made.inputStream.bufferedReader().readText()
            check(made.waitFor() == 0 && file.isFile) { "keytool could not make the host key: ${output.trim()}" }
            if (posix) Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        }
    }
}
