package app.islanddrop.core

/**
 * What the PC may fetch: only pictures that were listed for it, by random names made here. A picture keeps its name while
 * it is on the list; the last few that left it can still be fetched (a drag may have begun a moment ago).
 */
class ShelfList<T : Any>(private val keyOf: (T) -> Any, private val newId: () -> String = Lan::newId) {
    private val listed = LinkedHashMap<String, T>()
    private var last: List<String> = emptyList()

    /** The names for these pictures, newest first; null if nothing changed since the last time. */
    @Synchronized
    fun list(pictures: List<T>): List<Pair<String, T>>? {
        val now = pictures.map { p ->
            val id = listed.entries.firstOrNull { keyOf(it.value) == keyOf(p) }?.key ?: newId()
            listed.remove(id)
            listed[id] = p
            id to p
        }
        while (listed.size > KEEP) listed.remove(listed.keys.first())
        val ids = now.map { it.first }
        if (ids == last) return null
        last = ids
        return now
    }

    @Synchronized fun find(id: String): T? = listed[id]
    /** The next list() is new again: the PC just connected and knows nothing. */
    @Synchronized fun forgetLast() { last = emptyList() }
    @Synchronized fun clear() { listed.clear(); last = emptyList() }

    private companion object { const val KEEP = 20 }
}
