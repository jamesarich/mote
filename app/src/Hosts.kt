package dev.mote.client

import android.content.Context

data class Host(val name: String, val address: String, val pin: String) {
    companion object {
        /** A host from typed or passed-in text, or null when the address or PIN is missing. */
        fun of(name: CharSequence, address: CharSequence, pin: CharSequence): Host? {
            val clean = listOf(name, address, pin).map { it.toString().replace(Regex("[\\t\\n\\r]"), " ").trim() }
            if (clean[1].isEmpty() || clean[2].isEmpty()) return null
            return Host(clean[0].ifEmpty { clean[1] }, clean[1], clean[2])
        }
    }
}

/** Saved hosts, one per line as name, address and PIN separated by tabs. */
object Hosts {
    private fun prefs(context: Context) = context.getSharedPreferences("hosts", Context.MODE_PRIVATE)

    fun load(context: Context): List<Host> =
        prefs(context).getString("list", "").orEmpty().lines().mapNotNull { line ->
            line.split('\t').takeIf { it.size == 3 }?.let { Host(it[0], it[1], it[2]) }
        }

    fun save(context: Context, hosts: List<Host>) {
        val text = hosts.joinToString("\n") { "${it.name}\t${it.address}\t${it.pin}" }
        prefs(context).edit().putString("list", text).apply()
    }

    /** Saves [host] in place of [replacing] when given, and of any saved host with the same address. */
    fun put(context: Context, host: Host, replacing: Host? = null) {
        val current = load(context)
        val at = current.indexOf(replacing).takeIf { it >= 0 } ?: current.indexOfFirst { it.address == host.address }
        val kept = current.filter { it != replacing && it.address != host.address }
        save(context, if (at < 0) kept + host else kept.toMutableList().apply { add(at.coerceAtMost(size), host) })
    }
}
