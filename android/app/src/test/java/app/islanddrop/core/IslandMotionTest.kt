package app.islanddrop.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's island, frame by frame. ISLAND_FRAMES=<folder> also writes what it draws, for tools/island_frames.py. */
class IslandMotionTest {
    private class Recorder : IslandPen {
        val ops = mutableListOf<String>()
        var clip = floatArrayOf(0f, 0f, 186f, 400f)
        override fun fill(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float) { ops += "fill|$l|$t|$r|$b|$rad|$argb|$alpha" }
        override fun rim(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float, width: Float) { ops += "rim|$l|$t|$r|$b|$rad|$argb|$alpha|$width" }
        override fun picture(l: Float, t: Float, r: Float, b: Float, rad: Float, alpha: Float, lit: Float) { ops += "pic|$l|$t|$r|$b|$rad|$alpha|$lit" }
        override fun ring(cx: Float, cy: Float, rad: Float, width: Float, part: Float, argb: Int, alpha: Float) { ops += "ring|$cx|$cy|$rad|$width|$part|$argb|$alpha" }
        override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, argb: Int, alpha: Float) { ops += "line|$x1|$y1|$x2|$y2|$width|$argb|$alpha" }
        override fun text(s: String, x: Float, cy: Float, size: Float, argb: Int, alpha: Float, bold: Boolean, align: Int, room: Float) { ops += "text|$s|$x|$cy|$size|$argb|$alpha|$bold|$align|$room" }
        override fun inside(l: Float, t: Float, r: Float, b: Float, rad: Float, draw: () -> Unit) { clip = floatArrayOf(l, t, r, b); ops += "clip|$l|$t|$r|$b|$rad"; draw(); ops += "end" }
    }

    private fun play(name: String, m: IslandMotion, secs: Float, each: (Float) -> Unit) {
        val out = System.getenv("ISLAND_FRAMES")?.let { File(it, name).apply { mkdirs() } }
        for (i in 0 until (secs * 60).toInt()) {
            val t = i / 60f
            each(t)
            m.step(1 / 60f)
            val pen = Recorder()
            m.draw(pen)
            assertTrue("$name $t: size ${m.width} x ${m.height}", m.width in 5f..186f && m.height in 5f..260f)
            assertTrue("$name $t: the window holds it", m.height <= m.room + 0.01f)
            pen.ops.filter { it.startsWith("pic") }.forEach { op ->
                val v = op.split("|").drop(1).map { it.toFloat() }
                assertTrue("$name $t: picture outside $op", v[0] >= pen.clip[0] - 0.01f && v[2] <= pen.clip[2] + 0.01f && v[1] >= pen.clip[1] - 0.01f && v[3] <= pen.clip[3] + 0.01f)
            }
            if (out != null) File(out, "%04d.txt".format(i)).writeText(pen.ops.joinToString("\n"))
        }
    }

    private val three = listOf(IslandMotion.Button("Open", primary = true), IslandMotion.Button("Share"), IslandMotion.Button("Copy"))
    private fun photo(shift: Float = 0f, from: IslandMotion? = null) = IslandMotion(shift, false, from).apply {
        name = "Hills.jpg"; badge = "JPG"; hasPicture = true
    }
    private fun IslandMotion.at(p: Float) { receive(p); line = "From Home PC · ${(fraction * 100).toInt()}%" }
    private fun IslandMotion.here() { if (!done) { at(1f); finish(); offer(three) } }

    @Test fun aPhotoComesOpensAndGoesBack() {
        val m = photo()
        play("photo", m, 6.4f) { t -> if (t < 2.35f) m.at(t / 2.35f) else if (t < 4.8f) m.here() else m.away() }
        assertTrue("it is gone", m.gone)
        val pen = Recorder()
        m.draw(pen)
        assertEquals("nothing is left on the screen", emptyList<String>(), pen.ops)
    }

    @Test fun aFileKeepsTheSmallCardAndGetsItsButtons() {
        val m = IslandMotion().apply { name = "A very long name of an essay for school.docx"; badge = "DOCX" }
        play("file", m, 4f) { t ->
            if (t < 2f) m.at(t / 2f) else { m.here(); m.line = "2.1 MB · saved to Downloads" }
            if (t >= 1f && t < 2f) m.offer(listOf(IslandMotion.Button("Pause"), IslandMotion.Button("Decline", warn = true)))
        }
        assertEquals(IslandMotion.Stage.Wide, m.stage)
        assertTrue("at rest it isn't drawn again and again", !m.moving)
        assertTrue("three buttons side by side", m.spot(0).right < m.spot(1).left && m.spot(1).right < m.spot(2).left && m.spot(2).right <= 171.1f)
    }

    @Test fun theNextPhotoTakesOverWithoutClosing() {
        val a = photo()
        play("next-a", a, 2f) { a.here() }
        assertEquals(IslandMotion.Stage.Big, a.stage)
        val b = photo(from = a).apply { name = "Lake.jpg" }
        play("next-b", b, 2.5f) { t ->
            assertTrue("stays open", b.width > 150f)
            if (t < 1f) b.at(t) else b.here()
        }
        assertEquals(IslandMotion.Stage.Big, b.stage)
    }

    @Test fun aTinyFileAndAnEarlySwipe() {
        val m = photo()
        play("tiny", m, 2f) { m.here() }
        assertEquals("it still opens to the photo", IslandMotion.Stage.Big, m.stage)
        val s = photo()
        play("swipe", s, 1.5f) { t -> if (t > 0.3f) s.away() }
        assertTrue(s.gone)
    }

    @Test fun aLongTransferFoldsToAPillAndOpensAgain() {
        val m = IslandMotion().apply { name = "Film.mp4"; badge = "MP4" }
        play("fold", m, 6f) { t ->
            if (t < 4f) m.at(t / 4f) else if (!m.done) { m.receive(1f); m.finish(); m.unfold(); m.offer(three); m.line = "2.1 GB · saved to Downloads" }
            if (t in 1.8f..1.82f) m.fold()
            if (t in 3.0f..3.02f) assertTrue("a pill with nothing else to do ${m.width}", m.folded && m.width < 90f)
        }
        assertEquals(IslandMotion.Stage.Wide, m.stage)
        m.fold()
        assertTrue("what is finished doesn't fold", !m.folded)
        val quiet = IslandMotion()
        play("fold-quiet", quiet, 3f) { t -> if (t > 1.5f) quiet.fold() }
        assertTrue("folded and still: not drawn again and again", quiet.folded && !quiet.moving)
    }

    @Test fun severalFilesStayAPillAndEndInATickOrACross() {
        for (good in listOf(true, false)) {
            val m = IslandMotion().apply { name = "5 files"; line = "From your PC \u00b7 340 MB"; badge = "5" }
            play(if (good) "many" else "many-bad", m, 6.5f) { t ->
                if (t < 4f) m.at((t / 4f).coerceAtMost(if (good) 1f else 0.7f)) else if (!m.marked) { if (good) m.receive(1f); m.mark(good) }
                if (t in 2.2f..2.22f) m.fold()
                if (t >= 5.7f) m.away()
                if (t in 2.6f..5.6f) assertTrue("$t: only a pill ${m.width}", m.width < 90f)
                if (t in 5f..5.1f) {
                    m.unfold()
                    assertTrue("it doesn't open again", m.folded)
                    assertTrue("at rest it isn't drawn again and again", !m.moving)
                    val pen = Recorder()
                    m.draw(pen)
                    assertEquals("two strokes", 2, pen.ops.count { it.startsWith("line") })
                    assertTrue("in its colour", pen.ops.last { it.startsWith("ring") }.contains("|${if (good) IslandMotion.GREEN else IslandMotion.RED}|"))
                }
            }
            assertTrue(m.gone)
        }
    }

    @Test fun aQuestionShowsNoRing() {
        val m = IslandMotion().apply { name = "You\u2019re presenting"; line = "Use this phone as the clicker?"; badge = "PC"; ring = false }
        m.finish()
        m.offer(listOf(IslandMotion.Button("Use as clicker", primary = true), IslandMotion.Button("Not now")))
        play("ask", m, 2f) { val pen = Recorder(); m.draw(pen); assertTrue(pen.ops.none { it.startsWith("ring") }) }
        assertEquals(IslandMotion.Stage.Wide, m.stage)
    }

    @Test fun itGoesUpThroughTheEdgeWhereverTheCameraIs() {
        for (rise in listOf(0.5f, 4f, 14f)) {
            val m = IslandMotion(0f, false, null, 9f, rise)
            var last = 1e9f
            play("edge-$rise", m, 2f) { t ->
                if (t > 1.2f) m.away()
                val pen = Recorder()
                m.draw(pen)
                val b = pen.ops.firstOrNull { it.startsWith("fill") }?.split("|")?.get(4)?.toFloat() ?: -99f
                if (t > 1.25f) assertTrue("$rise $t: its lower end only goes up ($last to $b)", b <= last + 0.01f)
                if (t > 1.2f) last = b
            }
            assertTrue("$rise: gone", m.gone)
            val pen = Recorder()
            m.draw(pen)
            assertEquals("nothing is left at the camera", emptyList<String>(), pen.ops)
        }
    }

    @Test fun theCameraIsFoundInItsBox() {
        // A 60 px camera with its middle at y 58: its own outline, then a box from the edge with as much room below as above.
        for ((top, bottom) in listOf(28f to 88f, 0f to 116f)) {
            val c = IslandMotion.camera(510f, top, 570f, bottom)
            assertEquals(540f, c[0], 0.01f)
            assertEquals(58f, c[1], 0.01f)
            assertEquals(60f, c[2], 0.01f)
        }
    }

    @Test fun aLowCameraMovesTheContentDown() {
        val m = photo(shift = 14f)
        play("low", m, 3f) { t -> if (t > 1.5f) m.here() }
        val pen = Recorder()
        m.draw(pen)
        assertEquals(IslandMotion.CONTENT + 14f, pen.ops.first { it.startsWith("pic") }.split("|")[2].toFloat(), 0.5f)
    }

    @Test fun withAnimationsOffItIsJustThere() {
        val m = IslandMotion(0f, still = true).apply { name = "Hills.jpg"; hasPicture = true }
        repeat(60) { m.step(1 / 60f) }
        assertEquals(IslandMotion.CARD, m.width, 0.01f)
        m.away()
        repeat(20) { m.step(1 / 60f) }
        assertTrue(m.gone)
    }
}
