package dev.mote.client

import dev.mote.protocol.DEFAULT_PORT
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** A saved host. [id] stays the same when its name, address or PIN is edited. */
data class Host(val id: String, val name: String, val address: String, val pin: String) {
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

        /** A host from typed text, or null when the address or PIN is not usable. */
        @OptIn(ExperimentalUuidApi::class)
        fun of(name: CharSequence, address: CharSequence, pin: CharSequence, id: String = Uuid.random().toString()): Host? {
            val where = normalize(address) ?: return null
            val code = clean(pin).ifEmpty { return null }
            return Host(id, clean(name).ifEmpty { where }, where, code)
        }
    }
}

/** A small key-value store each platform provides. */
interface Settings {
    fun getString(key: String): String?

    fun putString(key: String, value: String)

    fun getBoolean(key: String, default: Boolean): Boolean = getString(key)?.toBooleanStrictOrNull() ?: default

    fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
}

/** Saved hosts, one per line as id, name, address and PIN separated by tabs. */
class Hosts(private val settings: Settings) {
    fun load(): List<Host> =
        settings.getString(KEY).orEmpty().lines().mapNotNull { line ->
            val parts = line.split('\t')
            when (parts.size) {
                4 -> Host(parts[0], parts[1], parts[2], parts[3])
                // Lists saved before hosts had ids.
                3 -> Host(parts[1], parts[0], parts[1], parts[2])
                else -> null
            }
        }

    private fun save(hosts: List<Host>) =
        settings.putString(KEY, hosts.joinToString("\n") { "${it.id}\t${it.name}\t${it.address}\t${it.pin}" })

    fun find(id: String): Host? = load().firstOrNull { it.id == id }

    /** Saves [host] over the one with its id, or at [index] (the end by default) when it is new. */
    fun put(host: Host, index: Int = Int.MAX_VALUE) {
        val current = load().toMutableList()
        val at = current.indexOfFirst { it.id == host.id }
        if (at >= 0) current[at] = host else current.add(index.coerceIn(0, current.size), host)
        save(current)
    }

    /** Saves a host given from outside the UI, over the saved one with the same address if there is one. */
    fun putByAddress(name: String?, address: String, pin: String): Host? {
        val where = Host.normalize(address) ?: return null
        val known = load().firstOrNull { it.address == where }
        val made = Host.of(name ?: known?.name ?: where, where, pin) ?: return null
        return (if (known == null) made else made.copy(id = known.id)).also { put(it) }
    }

    fun remove(id: String) = save(load().filter { it.id != id })

    private companion object {
        const val KEY = "list"
    }
}
