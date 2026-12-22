package app.islanddrop.core

/**
 * A file the PC sent a moment ago can be taken back (PROTOCOL.md "Taking a file back"), as long as nobody used it here.
 * Remembers which of this process's files are still untouched; after a restart nothing can be taken back.
 */
class TakeBack<T : Any>(private val now: () -> Long = System::currentTimeMillis) {
    enum class Answer(val word: String) { Taken("taken"), Used("used"), Unknown("unknown") }

    private class Item<T>(val what: T, val at: Long)

    private val fresh = HashMap<String, Item<T>>()
    private val used = LinkedHashSet<String>()
    private val wanted = LinkedHashMap<String, Long>()          // asked for while still arriving

    /** It's saved. True: the PC asked for it back meanwhile, so it goes right away. */
    @Synchronized
    fun saved(id: String, what: T): Boolean {
        if (wanted.remove(id)?.let { now() - it < KEEP_MS } == true) return true
        fresh.values.removeAll { now() - it.at > KEEP_MS }
        fresh[id] = Item(what, now())
        return false
    }

    /** Opened, copied or pasted here: it stays. */
    @Synchronized
    fun used(id: String) {
        if (fresh.remove(id) == null) return
        used.add(id)
        if (used.size > 200) used.remove(used.first())
    }

    /** The PC asks. With Taken, what to delete, or null when it is still arriving. */
    @Synchronized
    fun ask(id: String, arriving: Boolean): Pair<Answer, T?> {
        val item = fresh.remove(id)
        return when {
            item != null && now() - item.at <= KEEP_MS -> Answer.Taken to item.what
            item != null || id in used -> Answer.Used to null
            arriving -> {
                wanted[id] = now()
                if (wanted.size > 50) wanted.remove(wanted.keys.first())
                Answer.Taken to null
            }
            else -> Answer.Unknown to null
        }
    }

    /** Asked for while it was arriving (so "declined" was the PC's wish, not the user's). */
    @Synchronized
    fun gone(id: String): Boolean = wanted.remove(id) != null

    companion object {
        const val KEEP_MS = 30_000L
    }
}
