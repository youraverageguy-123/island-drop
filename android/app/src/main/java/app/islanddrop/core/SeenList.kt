package app.islanddrop.core

import java.io.File

/**
 * Replay protection (PROTOCOL.md): noncePrefixes of messages already saved or declined, kept until 48 h after
 * the later of when we saw them and their meta `t`. A plain text file: "<prefix> <keepUntilBase>" per line.
 */
class SeenList(private val file: File) {
    private val entries = LinkedHashMap<String, Long>()
    private var loaded = false

    @Synchronized
    private fun load() {
        if (loaded) return
        loaded = true
        if (!file.exists()) return
        file.readLines().forEach { line ->
            val parts = line.trim().split(' ')
            if (parts.size == 2) parts[1].toLongOrNull()?.let { entries[parts[0]] = it }
        }
    }

    @Synchronized
    fun has(prefix: String, now: Long = System.currentTimeMillis()): Boolean {
        load()
        val t = entries[prefix] ?: return false
        return t >= now - IslandCrypto.META_MAX_AGE_MS
    }

    @Synchronized
    fun add(prefix: String, metaT: Long, now: Long = System.currentTimeMillis()) {
        load()
        entries[prefix] = maxOf(now, metaT)
        entries.entries.removeAll { it.value < now - IslandCrypto.META_MAX_AGE_MS }
        while (entries.size > 4096) entries.remove(entries.keys.first())
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(entries.entries.joinToString("\n") { "${it.key} ${it.value}" })
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        loaded = true
        file.delete()
    }

    /** Stale (outside the time window) or already handled: never save it again. */
    fun isReplay(meta: IslandCrypto.Meta): Boolean = meta.stale || has(meta.noncePrefix)
}
