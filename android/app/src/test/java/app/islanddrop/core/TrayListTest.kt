package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrayListTest {
    private fun item(name: String, size: Long, uri: String? = null) = TrayItem(Lan.newId(), name, size, "image/jpeg", uri)

    @Test fun `the same file on both sides is one line`() {
        val pc = listOf(item("Notes.pdf", 10), item("Film.mp4", 20), item("Poster.jpg", 30))
        val mine = listOf(item("IMG_2041.jpg", 40, "content://a/1"), item("poster.JPG", 30, "content://a/2"), item("Film.mp4", 21, "content://a/3"))
        val rows = TrayList.rows(pc, mine) { if (it.name == "Notes.pdf") "history" else null }
        assertEquals(listOf("Notes.pdf", "Film.mp4", "Poster.jpg", "IMG_2041.jpg", "Film.mp4"), rows.map { it.item.name })
        assertEquals(listOf(true, false, true, false, false), rows.map { it.both })
        assertEquals(listOf(true, false, true, true, true), rows.map { it.here })
    }

    @Test fun `odd lists from the other side`() {
        assertNull(TrayList.read(mapOf("off" to true)))
        assertNull(TrayList.read(emptyMap()))
        assertNull(TrayList.read(mapOf("items" to "x")))
        assertEquals(0, TrayList.read(mapOf("items" to listOf(null, 5.0, mapOf("id" to "../../x", "size" to 1.0), mapOf("id" to Lan.newId()))))!!.size)
        val id = Lan.newId()
        fun one(i: String, name: String = "a.jpg", type: String = "file") = mapOf("id" to i, "type" to type, "name" to name, "size" to 5.0)
        assertEquals(1, TrayList.read(mapOf("items" to listOf(one(id), one(id))))!!.size)
        assertEquals(0, TrayList.read(mapOf("items" to listOf(one(id, type = "text"))))!!.size)
        assertEquals(TrayList.MAX, TrayList.read(mapOf("items" to List(60) { one(Lan.newId()) }))!!.size)
        assertFalse(TrayList.read(mapOf("items" to listOf(one(id, "../../etc/a.jpg"))))!![0].first.name.contains('/'))
    }

    @Test fun `what was added here survives a restart`() {
        val mine = listOf(item("a \"b\".jpg", 40, "content://a/1"), item("c", 0, "content://a/2"))
        assertEquals(mine, TrayList.readMine(TrayList.write(mine)))
        assertTrue(TrayList.readMine(null).isEmpty() && TrayList.readMine("{").isEmpty() && TrayList.readMine("[{\"id\":1}]").isEmpty())
    }
}
