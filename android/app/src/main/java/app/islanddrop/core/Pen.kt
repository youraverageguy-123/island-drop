package app.islanddrop.core

import kotlin.math.ceil
import kotlin.math.hypot

/**
 * What a finger writes, as a pen would: a smooth line, thinner where it was quick. Everything is measured in the pad's
 * short side, so it doesn't matter how big the phone is. Written on the screen's thread, read by the one that sends it.
 */
class Pen {
    /** x, y and width of every dot, one after the other. */
    class Line { var data = FloatArray(384); var size = 0 }

    /** Something the PC doesn't have yet: "clear", or some dots (in 1/10000) of one line. */
    class Piece internal constructor(val clear: Boolean, val line: Int, val dots: List<Int>, internal val era: Int, internal val upTo: Int)

    private val all = ArrayList<Line>()
    val lines: List<Line> get() = all
    private var era = 0                         // counts what makes earlier pieces worthless
    private var clear = false
    private var line = 0                        // the PC has everything up to here
    private var at = 0
    private var down = false
    private var count = 0
    // The finger now, the last point between two of its places, the time and the width there.
    private var x = 0f; private var y = 0f; private var mx = 0f; private var my = 0f; private var t = 0L; private var w = START

    val empty: Boolean @Synchronized get() = all.isEmpty()
    val dots: Int @Synchronized get() = count

    @Synchronized fun down(px: Float, py: Float, ms: Long) {
        if (down) up()
        if (all.size >= MAX_LINES || count >= MAX_DOTS) return
        all.add(Line())
        down = true
        x = px; y = py; mx = px; my = py; t = ms; w = START
        put(px, py, START)
    }

    @Synchronized fun move(px: Float, py: Float, ms: Long) {
        if (!down) return
        val far = hypot(px - x, py - y)
        if (far < STILL) return                   // a resting finger trembles
        val speed = far * 1000f / (ms - t).coerceIn(1, 100)
        val to = SLOW + (FAST - SLOW) * (speed / QUICK).coerceIn(0f, 1f)
        val next = w + (to - w) * 0.3f
        curve((x + px) / 2, (y + py) / 2, next)
        x = px; y = py; t = ms; w = next
    }

    @Synchronized fun up() {
        if (!down) return
        val l = all.last()
        if (l.size == 3) { l.data[2] = POINT }     // only touched: the dot of an i
        else { val lx = x; val ly = y; curve(lx, ly, w * 0.7f) }
        down = false
    }

    /** From the last middle to this one, bent towards where the finger was. */
    private fun curve(tx: Float, ty: Float, tw: Float) {
        val before = hypot(x - mx, y - my)
        val after = hypot(tx - x, ty - y)
        val straight = before == 0f || after == 0f                            // a line's first and last bit
        // A bend is at most twice as quick as its longer half.
        val n = ceil((if (straight) before + after else 2 * maxOf(before, after)) / STEP).toInt().coerceIn(1, 400)
        val sx = mx; val sy = my; val sw = w; val cx = if (straight) (mx + tx) / 2 else x; val cy = if (straight) (my + ty) / 2 else y
        for (i in 1..n) {
            val u = i.toFloat() / n; val v = 1 - u
            put(v * v * sx + 2 * v * u * cx + u * u * tx, v * v * sy + 2 * v * u * cy + u * u * ty, sw + (tw - sw) * u)
        }
        mx = tx; my = ty
    }

    private fun put(px: Float, py: Float, pw: Float) {
        if (count >= MAX_DOTS) return
        val l = all.last()
        if (l.size + 3 > l.data.size) l.data = l.data.copyOf(l.data.size * 2)
        l.data[l.size] = px; l.data[l.size + 1] = py; l.data[l.size + 2] = pw
        l.size += 3
        count++
    }

    /** Wiped, here and on the PC. */
    @Synchronized fun wipe() { all.clear(); count = 0; down = false; again() }

    /** The PC missed some of it: all of it, from the beginning. */
    @Synchronized fun again() { era++; clear = true; line = 0; at = 0 }

    /** Nothing of this belongs to anybody any more. */
    @Synchronized fun forget() { all.clear(); count = 0; down = false; era++; clear = false; line = 0; at = 0 }

    /** The next piece the PC needs, of at most so many dots. The same one again until it was [sent]. */
    @Synchronized fun next(most: Int): Piece? {
        if (clear) return Piece(true, 0, emptyList(), era, 0)
        while (line < all.size - 1 && at >= all[line].size) { line++; at = 0 }
        val l = all.getOrNull(line) ?: return null
        if (at >= l.size || down && line == all.size - 1 && l.size == 3) return null      // not known yet whether it is only a dot
        val to = minOf(l.size, at + most * 3)
        return Piece(false, line, List(to - at) { (l.data[at + it] * 10000f + 0.5f).toInt().coerceIn(0, 99_999) }, era, to)
    }

    @Synchronized fun sent(p: Piece) {
        if (p.era != era) return
        if (p.clear) clear = false else { line = p.line; at = p.upTo }
    }

    companion object {
        const val MAX_DOTS = 12_000
        const val MAX_LINES = 300
        private const val STEP = 0.008f            // between two dots
        private const val STILL = 0.0035f
        private const val SLOW = 0.0165f           // widths
        private const val FAST = 0.0060f
        private const val START = 0.0110f
        private const val POINT = 0.0200f
        private const val QUICK = 4.5f             // short sides a second
    }
}

/** A piece on its way to the PC. */
object Ink {
    const val DOTS = 100                             // the relay takes no signal over 2800 characters
    fun fields(id: String, p: Pen.Piece): Map<String, Any?> = if (p.clear) mapOf("id" to id, "clear" to true) else mapOf("id" to id, "s" to p.line, "p" to p.dots)
}
