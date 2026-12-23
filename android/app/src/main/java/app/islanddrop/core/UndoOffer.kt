package app.islanddrop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What was just removed and can still come back. More removals in the meantime join it, and one Undo brings back all
 * of it. later: runs something after so many milliseconds; over: the time is up, for good.
 */
class UndoOffer<T>(private val clock: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val over: (List<T>) -> Unit = {}) {
    data class State<T>(val items: List<T>, val since: Long, val lasts: Long)

    private val _now = MutableStateFlow<State<T>?>(null)
    val now: StateFlow<State<T>?> = _now

    fun took(items: List<T>, lasts: Long) {
        if (items.isEmpty()) return
        val s = synchronized(this) { State(_now.value?.items.orEmpty() + items, clock(), lasts).also { _now.value = it } }
        later(lasts) { end(s) }
    }

    /** Undo: what to put back (nothing if the time is up). */
    @Synchronized fun back(): List<T> = _now.value?.items.orEmpty().also { _now.value = null }

    /** Neither undone nor carried out. */
    @Synchronized fun forget() { _now.value = null }

    private fun end(s: State<T>) {
        synchronized(this) { if (_now.value !== s) return else _now.value = null }
        over(s.items)
    }
}

object PutBack {
    /** [items] back in a list that is newest first, each where it was by its time. */
    fun <T> into(list: List<T>, items: List<T>, id: (T) -> String, at: (T) -> Long): List<T> {
        val ids = items.map(id).toSet()
        val res = list.filterTo(ArrayList(list.size + items.size)) { id(it) !in ids }
        for (e in items) {
            val i = res.indexOfFirst { at(it) < at(e) }
            res.add(if (i < 0) res.size else i, e)
        }
        return res
    }
}

/** The words for removing. files: how many of them are files (texts have nothing that stays). */
object RemoveWords {
    fun removed(count: Int, files: Int): String =
        "$count removed" + when (files) { 0 -> ""; 1 -> " · the file stays"; else -> " · the files stay" }

    fun offTray(names: List<String>): String =
        when {
            names.size > 1 -> "${names.size} off the tray · the files stay"
            names[0].length <= 12 -> "${names[0]} is off · the file stays"
            else -> "1 off the tray · the file stays"                    // a longer name wouldn't fit beside Undo
        }

    fun saved(count: Int, files: Int): String = when {
        count == 1 -> "It is saved on this phone too."
        files == count -> if (count == 2) "Both are saved on this phone too." else "All $count are saved on this phone too."
        else -> "$files of them ${if (files == 1) "is" else "are"} saved on this phone too."
    }
}
