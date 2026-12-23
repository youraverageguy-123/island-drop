package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UndoOfferTest {
    private var time = 0L
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val gone = mutableListOf<List<String>>()
    private val offer = UndoOffer<String>({ time }, { ms, f -> timers.add(time + ms to f) }, { gone.add(it) })
    private fun go(to: Long) {
        time = to
        val due = timers.filter { it.first <= to }
        timers.removeAll(due)
        due.forEach { it.second() }
    }

    @Test fun `carried out only when the time is up`() {
        offer.took(listOf("a"), 6000)
        go(5999)
        assertEquals(0, gone.size)
        go(6000)
        assertEquals(listOf(listOf("a")), gone)
        assertNull(offer.now.value)
        assertEquals(emptyList<String>(), offer.back())
    }

    @Test fun `a second removal joins the first and starts the time again`() {
        offer.took(listOf("a"), 6000)
        go(4000)
        offer.took(listOf("b", "c"), 6000)
        go(6000)                                         // the first one's timer means nothing now
        assertEquals(0, gone.size)
        assertEquals(listOf("a", "b", "c"), offer.now.value!!.items)
        go(10000)
        assertEquals(listOf(listOf("a", "b", "c")), gone)
    }

    @Test fun `undone is never carried out`() {
        offer.took(listOf("a", "b"), 6000)
        assertEquals(listOf("a", "b"), offer.back())
        offer.took(listOf("c"), 9000)
        go(6000)
        assertEquals(0, gone.size)
        go(9000)
        assertEquals(listOf(listOf("c")), gone)
        offer.took(listOf("d"), 6000)
        offer.forget()
        go(20000)
        assertEquals(1, gone.size)
        offer.took(emptyList(), 6000)
        assertNull(offer.now.value)
    }

    private data class E(val id: String, val at: Long)
    private fun back(list: List<E>, items: List<E>) = PutBack.into(list, items, { it.id }, { it.at })

    @Test fun `everything comes back where it was`() {
        val all = listOf(E("a", 90), E("b", 80), E("c", 80), E("d", 70), E("e", 10))
        for (mask in 0 until 32) {
            val taken = all.filterIndexed { i, _ -> mask shr i and 1 == 1 }
            assertEquals(all.map { it.id }.toSet(), back(all - taken.toSet(), taken).map { it.id }.toSet())
            val res = back(all - taken.toSet(), taken)
            assertEquals(all.map { it.at }, res.map { it.at })
        }
        assertEquals(all, back(emptyList(), all))
        assertEquals(listOf("new", "a", "b"), back(listOf(E("new", 99), E("b", 80)), listOf(E("a", 90))).map { it.id })
        assertEquals(listOf("a", "b"), back(listOf(E("a", 90), E("b", 80)), listOf(E("a", 90))).map { it.id })   // never twice
    }

    @Test fun words() {
        assertEquals("1 removed · the file stays", RemoveWords.removed(1, 1))
        assertEquals("6 removed · the files stay", RemoveWords.removed(6, 5))
        assertEquals("2 removed", RemoveWords.removed(2, 0))
        assertEquals("Poster.png is off · the file stays", RemoveWords.offTray(listOf("Poster.png")))
        assertEquals("1 off the tray · the file stays", RemoveWords.offTray(listOf("Screenshot_20261223_1142.png")))
        assertEquals("5 off the tray · the files stay", RemoveWords.offTray(List(5) { "x" }))
        assertEquals("Both are saved on this phone too.", RemoveWords.saved(2, 2))
        assertEquals("All 3 are saved on this phone too.", RemoveWords.saved(3, 3))
        assertEquals("1 of them is saved on this phone too.", RemoveWords.saved(3, 1))
        assertEquals("It is saved on this phone too.", RemoveWords.saved(1, 1))
    }
}
