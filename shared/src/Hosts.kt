package dev.mote.client

import dev.mote.protocol.DEFAULT_PORT
import dev.mote.protocol.Pairing
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A saved host. [id] stays the same when its name, address or pairing code is edited. [fingerprint] is the host's
 * certificate fingerprint in hex once the client has paired with it, and empty before.
 */
data class Host(val id: String, val name: String, val address: String, val code: String, val fingerprint: String = "") {
    val hostName: String get() = split(address).first
    val port: Int get() = split(address).second ?: DEFAULT_PORT

    companion object {
        // One colon separates a port; more than one is a bare IPv6 address.
        private fun split(address: String): Pair<String, Int?> =
            if (address.count { it == ':' } == 1) {
                address.substringBefore(':') to address.substringAfter(':').toIntOrNull()
            } else {
                address to null
            }

        private fun clean(text: CharSequence) = text.toString().replace(Regex("[\\t\\n\\r]"), " ").trim()

        /** The stored form of a typed address, without the default port, or null when it is not usable. */
        fun normalize(address: CharSequence): String? {
            val text = clean(address)
            if (text.isEmpty() || text.any(Char::isWhitespace)) return null
            if (text.count { it == ':' } != 1) return text
            val (name, port) = split(text)
            if (name.isEmpty() || port == null || port !in 1..65535) return null
            return if (port == DEFAULT_PORT) name else text
        }

        /** A host from typed text, or null when the address or pairing code is not usable. */
        @OptIn(ExperimentalUuidApi::class)
        fun of(name: CharSequence, address: CharSequence, code: CharSequence, id: String = Uuid.random().toString()): Host? {
            val where = normalize(address) ?: return null
            // A host shows its code in two groups.
            val typed = clean(code).filterNot { it == ' ' || it == '-' }
            if (typed.length <= Pairing.CHECK_DIGITS) return null
            return Host(id, clean(name).ifEmpty { where }, where, typed)
        }
    }
}

/** A host seen on the network. Nothing in it is trusted: pairing with its code decides. */
data class Found(val name: String, val address: String) {
    companion object {
        /** A found host's address as a saved host would store it; [host] is an IP address or a name. */
        fun of(name: String, host: String, port: Int): Found? {
            val bare = host.removeSuffix(".")
            // A bare IPv6 address cannot carry a port in the saved form.
            val text = if (':' in bare) bare else "$bare:$port"
            return Host.normalize(text)?.let { Found(name.take(MAX_NAME).ifBlank { it }, it) }
        }
    }
}

/** How many hosts a client lists from the network; anything on it can announce more. */
const val MAX_FOUND = 32
private const val MAX_NAME = 64

/** The [found] hosts that are not saved yet, one per address. */
fun unsaved(found: List<Found>, hosts: List<Host>): List<Found> {
    val known = hosts.mapTo(HashSet()) { it.address }
    return found.filter { it.address !in known }.distinctBy { it.address }
}

/** A small key-value store each platform provides. */
interface Settings {
    fun getString(key: String): String?

    fun putString(key: String, value: String)

    fun getBoolean(key: String, default: Boolean): Boolean = getString(key)?.toBooleanStrictOrNull() ?: default

    fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
}

/** Saved hosts, one per line as id, name, address, pairing code and fingerprint separated by tabs. */
class Hosts(private val settings: Settings) {
    fun load(): List<Host> =
        settings.getString(KEY).orEmpty().lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size == 5) Host(parts[0], parts[1], parts[2], parts[3], parts[4]) else null
        }

    private fun save(hosts: List<Host>) =
        settings.putString(KEY, hosts.joinToString("\n") { "${it.id}\t${it.name}\t${it.address}\t${it.code}\t${it.fingerprint}" })

    fun find(id: String): Host? = load().firstOrNull { it.id == id }

    /**
     * Saves [host] over the one with its id, or at [index] (the end by default) when it is new. A host that is
     * edited stays paired only while its address and pairing code stay the same.
     */
    fun put(host: Host, index: Int = Int.MAX_VALUE) {
        val current = load().toMutableList()
        val at = current.indexOfFirst { it.id == host.id }
        if (at < 0) {
            current.add(index.coerceIn(0, current.size), host)
        } else {
            val old = current[at]
            val same = old.address == host.address && old.code == host.code
            current[at] = if (same && host.fingerprint.isEmpty()) host.copy(fingerprint = old.fingerprint) else host
        }
        save(current)
    }

    /** Saves a host given from outside the UI, over the saved one with the same address if there is one. */
    fun putByAddress(name: String?, address: String, code: String): Host? {
        val where = Host.normalize(address) ?: return null
        val known = load().firstOrNull { it.address == where }
        val made = Host.of(name ?: known?.name ?: where, where, code) ?: return null
        return (if (known == null) made else made.copy(id = known.id)).also { put(it) }
    }

    /** Keeps the [fingerprint] of the host with [id] after a pairing. One that is kept already stays. */
    fun paired(id: String, fingerprint: String) {
        val host = find(id) ?: return
        if (host.fingerprint.isEmpty()) save(load().map { if (it.id == id) it.copy(fingerprint = fingerprint) else it })
    }

    fun remove(id: String) = save(load().filter { it.id != id })

    private companion object {
        const val KEY = "list"
    }
}
