package app.islanddrop.core

/**
 * What the PC watches while nobody is there, as it tells it: always the whole list. Works out what to show, what has just
 * become ready, and what goes. Times are this phone's clock since it was switched on, in milliseconds.
 */
class AlongList {
    data class Thing(val key: String, val title: String, val percent: Int?, val state: Int, val timer: Boolean, val endsAt: Long?) {
        val ready get() = state == READY
    }
    /** `alert`: it is news worth a sound (ready, or something is wrong with it). */
    data class Show(val slot: Int, val thing: Thing, val alert: Boolean)
    data class Change(val show: List<Show>, val gone: List<Int>)

    private val slots = arrayOfNulls<Thing>(SLOTS)
    private val hidden = HashSet<String>()                 // swiped away
    var heard = 0L
        private set
    /** Something is still going on, so silence means something. */
    val waiting: Boolean @Synchronized get() = slots.any { it != null && !it.ready }
    @Synchronized fun now(): List<Show> = slots.mapIndexedNotNull { i, t -> t?.let { Show(i, it, false) } }

    @Synchronized fun take(items: List<*>, now: Long): Change {
        heard = now
        val next = items.mapNotNull { read(it, now) }.distinctBy { it.key }.take(SLOTS)
        val gone = ArrayList<Int>()
        val show = ArrayList<Show>()
        hidden.retainAll(next.map { it.key }.toSet())
        for (i in slots.indices) {
            val was = slots[i] ?: continue
            if (next.none { it.key == was.key }) { slots[i] = null; gone.add(i) }
        }
        for (t in next) {
            var i = slots.indexOfFirst { it?.key == t.key }
            val was = if (i >= 0) slots[i] else null
            val alert = t.state >= WRONG && was?.state != t.state
            if (alert) hidden.remove(t.key)                  // that is news, also for somebody who didn't want to see it grow
            if (t.key in hidden) continue
            if (i < 0) i = slots.indexOfFirst { it == null }
            if (i < 0) continue
            // The same end, but for the way it took: the countdown isn't set again for that.
            val same = if (was?.endsAt != null && t.endsAt != null && kotlin.math.abs(was.endsAt - t.endsAt) < 2_500) t.copy(endsAt = was.endsAt) else t
            if (same == was) continue
            slots[i] = same
            show.add(Show(i, same, alert))
        }
        return Change(show, gone - show.map { it.slot }.toSet())
    }

    /** The timer's end came, by this phone's own clock: the PC may be out of reach. */
    @Synchronized fun timeUp(now: Long): Show? {
        val i = slots.indexOfFirst { it != null && it.timer && it.state == GOING && it.endsAt != null && it.endsAt <= now + 1_500 }
        if (i < 0) return null
        val t = slots[i]!!.copy(state = READY, endsAt = null)
        slots[i] = t
        return Show(i, t, true)
    }

    @Synchronized fun hide(key: String) { slots.indexOfFirst { it?.key == key }.takeIf { it >= 0 }?.let { slots[it] = null; hidden.add(key) } }
    /** Somebody is at the PC again. */
    @Synchronized fun clear(): List<Int> { hidden.clear(); return slots.indices.filter { slots[it] != null }.onEach { slots[it] = null } }

    private fun read(any: Any?, now: Long): Thing? {
        val m = any as? Map<*, *> ?: return null
        val key = (m["k"] as? String)?.takeIf { it.isNotEmpty() && it.length <= 64 } ?: return null
        val title = (m["t"] as? String)?.filter { it >= ' ' }?.trim()?.take(80)?.ifEmpty { null } ?: return null
        val state = (m["s"] as? Double)?.takeIf { it in 0.0..3.0 }?.toInt() ?: GOING
        val percent = (m["p"] as? Double)?.takeIf { it in 0.0..100.0 }?.toInt()
        val timer = m["timer"] == true
        val left = (m["left"] as? Double)?.takeIf { it in 0.0..1e6 }
        return Thing(key, title, percent, state, timer, if (state == GOING && timer && left != null) now + (left * 1000).toLong() else null)
    }

    companion object {
        const val SLOTS = 3
        const val GOING = 0
        const val WAITING = 1
        const val WRONG = 2
        const val READY = 3
        const val QUIET = 95_000L                             // three signs of life missed
    }
}
