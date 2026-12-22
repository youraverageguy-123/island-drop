package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfListTest {
    private val s = ShelfList<String>({ it })

    @Test fun `names stay while a picture is listed, and nothing else can be fetched`() {
        val a = s.list(listOf("c", "b", "a"))!!
        assertEquals(listOf("c", "b", "a"), a.map { it.second })
        assertEquals(3, a.map { it.first }.toSet().size)
        assertTrue(a.all { Lan.ID.matches(it.first) })
        assertNull("nothing new", s.list(listOf("c", "b", "a")))
        val b = s.list(listOf("d", "c", "b"))!!
        assertEquals(a[0].first, b[1].first)
        assertEquals("a", s.find(a[2].first))                      // it just left the list: a drag may still want it
        assertNull(s.find("AAAAAAAAAAA")); assertNull(s.find("a")); assertNull(s.find(""))
        for (i in 0..40) s.list(listOf("x$i"))
        assertNull(s.find(a[2].first))
    }

    @Test fun `a new connection gets everything again, switched off gives nothing`() {
        val a = s.list(listOf("a"))!!
        s.forgetLast()
        assertEquals(a, s.list(listOf("a")))
        s.clear()
        assertNull(s.find(a[0].first))
        assertNotNull(s.list(listOf("a")))
        s.forgetLast()
        assertNull(ShelfList<String>({ it }).list(emptyList()))
    }
}
