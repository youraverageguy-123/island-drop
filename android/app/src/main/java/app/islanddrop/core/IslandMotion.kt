package app.islanddrop.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** What the island is drawn with: Android's Canvas in the app, a recorder in the tests. Units: the screen is 186 wide. */
interface IslandPen {
    fun fill(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float)
    fun rim(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float, width: Float)
    /** The picture, cropped to fill; up to `lit` (0..1, from the bottom) it is bright, above it dim. */
    fun picture(l: Float, t: Float, r: Float, b: Float, rad: Float, alpha: Float, lit: Float)
    fun ring(cx: Float, cy: Float, rad: Float, width: Float, part: Float, argb: Int, alpha: Float)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, argb: Int, alpha: Float)       // with round ends
    /** One line, cut in the middle when it doesn't fit. align: -1 from x on, 0 around x. */
    fun text(s: String, x: Float, cy: Float, size: Float, argb: Int, alpha: Float, bold: Boolean, align: Int, room: Float)
    fun inside(l: Float, t: Float, r: Float, b: Float, rad: Float, draw: () -> Unit)
}

/**
 * The phone's own island: it comes out of the camera as a pill, opens into a card, shows a photo large with its
 * buttons, and goes back into the camera. Only the shape, the motion and the drawing; no Android in here.
 * `shift`: how far the card's content moves down, for a phone whose status bar or camera reaches lower.
 * It comes out of the top edge of the screen and goes back into it, straight through the camera: what a phone says about
 * where its camera is can be a rough box around it, so nothing here ends at that spot. `hole`: how wide the camera is,
 * and the drop it goes in as. `rise`: how far below the edge of the screen the island hangs.
 */
class IslandMotion(private val shift: Float = 0f, private val still: Boolean = false, from: IslandMotion? = null, private val hole: Float = 10f, private val rise: Float = TOP) {
    enum class Stage { Tucked, Pill, Wide, Big }
    class Button(val label: String, val primary: Boolean = false, val warn: Boolean = false)
    class Spot(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private class Spring(var value: Float) {
        var speed = 0f
        fun step(dt: Float, target: Float) {
            val grow = target > value && target > 60f
            val k = if (grow) 380f else 230f
            val c = if (grow) 26f else 24f
            var left = dt
            while (left > 0f) {
                val d = min(left, 0.002f)
                speed += (-k * (value - target) - c * speed) * d
                value += speed * d
                left -= d
            }
            if (abs(value - target) < 0.02f && abs(speed) < 0.02f) { value = target; speed = 0f }
        }
    }

    var name = ""
    var line = ""
    var badge = ""
    var hasPicture = false
    var ring = true                    // off for a question: nothing is arriving
    var fraction = 0f
        private set
    var done = false
        private set
    var buttons: List<Button> = emptyList()
        private set
    private var open: Boolean = from != null && from.stage >= Stage.Wide     // the next file: the card is already there
    var stage: Stage = if (open) Stage.Wide else Stage.Pill
        private set

    private val w: Spring = Spring(from?.w?.value ?: hole)
    private val h: Spring = Spring(from?.h?.value ?: 17f)
    private val up: Spring = Spring(from?.up?.value ?: 1f)       // 0: hanging there, 1: all of it above the edge
    private var now = 0f
    private var lit = 0f
    private var wideAt = if (open) 0f else NEVER
    private var bigAt = NEVER
    private var buttonsAt = NEVER
    private var doneAt = NEVER
    private var awayAt = NEVER
    private var foldAt = NEVER
    private var markAt = NEVER
    private var good = true
    private var awayFrom = Stage.Wide
    private var shrinking = open && from?.stage == Stage.Big        // the next photo starts where the large one was

    val width: Float get() = max(hole, w.value)
    val height: Float get() = max(hole, h.value)
    /** The height the island needs until it is where it is going, for the window around it. */
    val room: Float get() = max(h.value, targetH()) * 1.06f + 4f
    val going: Boolean get() = stage == Stage.Tucked
    val gone: Boolean get() = going && now > awayAt + 0.2f && (still || up.value > 0.99f)

    fun receive(part: Float) { fraction = part.coerceIn(0f, 1f) }
    fun finish() { if (!done) { done = true; doneAt = now } }
    fun offer(list: List<Button>) {
        if (list.map { it.label } == buttons.map { it.label }) return
        if (list.size != buttons.size) buttonsAt = if (stage == Stage.Pill) NEVER else now
        buttons = list
    }
    /** Back to a card with only words: what it showed is gone. */
    fun plain() {
        hasPicture = false
        if (stage == Stage.Big) stage = Stage.Wide
    }
    /** A long transfer: back to a pill around the camera, until something is said or it is tapped. */
    fun fold() {
        if (stage != Stage.Wide || done || buttons.isNotEmpty()) return
        stage = Stage.Pill
        foldAt = now
        open = false
    }
    val folded: Boolean get() = stage == Stage.Pill && foldAt < NEVER
    /** Several files are over: the pill's ring turns into a green tick or a red cross. */
    fun mark(ok: Boolean) { if (!marked) { good = ok; markAt = now } }
    val marked: Boolean get() = markAt < NEVER
    fun unfold() {
        if (!folded || marked) return
        stage = Stage.Wide
        wideAt = now
        foldAt = NEVER
        if (buttons.isNotEmpty()) buttonsAt = now
    }
    fun away() {
        if (going) return
        awayFrom = stage
        stage = Stage.Tucked
        awayAt = now
    }

    fun step(dt: Float) {
        now += dt
        if (stage == Stage.Pill && !folded && now >= PILL) {
            stage = Stage.Wide
            wideAt = now
            if (buttons.isNotEmpty()) buttonsAt = now
        }
        // The photo grows once the file is here and the card has had a moment.
        if (stage == Stage.Wide && done && hasPicture && now >= wideAt + 0.25f) {
            stage = Stage.Big
            bigAt = now
            buttonsAt = now
        }
        if (still) {
            w.value = targetW()
            h.value = targetH()
            up.value = 0f
            lit = fraction
        } else {
            w.step(dt, targetW())
            h.step(dt, targetH())
            up.step(dt, if (going && now > awayAt + 0.2f) 1f else 0f)        // first it narrows to a drop
            if (going) up.value = min(1f, up.value) else up.value = max(0f, up.value)
            lit += (fraction - lit) * (1f - exp(-14f * dt))
        }
        if (abs(lit - fraction) < 0.002f) lit = fraction
    }

    /** Something still changes: draw the next frame too. */
    val moving: Boolean
        get() = going || (stage == Stage.Pill && !folded) || w.value != targetW() || h.value != targetH() || up.value != 0f || lit != fraction ||
            (stage == Stage.Wide && done && hasPicture) || listOf(wideAt, bigAt, buttonsAt, doneAt, foldAt, markAt).any { it < NEVER && now < it + 0.5f }

    private fun targetW() = when (stage) { Stage.Tucked -> hole; Stage.Pill -> if (!open && !folded && now < 0.13f) hole else 88f; else -> CARD }
    private fun targetH(at: Stage = stage) = when (at) {
        Stage.Tucked -> 17f
        Stage.Pill -> 19f
        Stage.Wide -> WIDE + shift + if (buttons.isEmpty()) 0f else 27f
        Stage.Big -> BIG + shift
    }

    /** Where button i is, once it is there. */
    fun spot(i: Int): Spot {
        val n = max(1, buttons.size)
        val each = (156f - 3f * (n - 1)) / n
        val bottom = TOP + targetH(if (going) awayFrom else stage) - 8f
        return Spot(15f + i * (each + 3f), bottom - 21f, 15f + i * (each + 3f) + each, bottom)
    }

    private class Place(val cx: Float, val cy: Float, val hw: Float, val hh: Float, val rad: Float)
    private fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
    private fun mix(a: Place, b: Place, k: Float) =
        Place(mix(a.cx, b.cx, k), mix(a.cy, b.cy, k), mix(a.hw, b.hw, k), mix(a.hh, b.hh, k), mix(a.rad, b.rad, k))
    private fun smooth(x: Float): Float { val k = x.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }
    private fun come(at: Float, dur: Float) = if (still) (if (now >= at) 1f else 0f) else smooth((now - at) / dur)
    private fun leave(at: Float, dur: Float) = 1f - come(at, dur)

    fun draw(pen: IslandPen) {
        val wide = width
        val high = height
        val show = if (still) come(0f, 0f) * leave(awayAt, 0f) else 1f
        if (show <= 0.01f) return
        val l = MID - wide / 2
        val r = MID + wide / 2
        // Its top goes ahead: it stretches up to the edge, then the rest of it is pulled in after.
        val e = up.value
        val t = TOP - smooth(e * 1.7f) * (rise + 12f)
        val b = TOP + high - e * (rise + high + 2f)
        if (b <= TOP - rise || b - t < 1f) return
        val rad = min(min(wide, b - t) / 2, 22f)
        pen.fill(l, t, r, b, rad, BLACK, show)
        pen.inside(l, t, r, b, rad) { content(pen, wide, high, t, b, show) }
        pen.rim(l, t, r, b, rad, WHITE, 0.24f * show, 0.8f)      // enough to see it over a black app
    }

    private fun content(pen: IslandPen, wide: Float, high: Float, top: Float, bottom: Float, show: Float) {
        val mid = ((high - 19f) / (WIDE + shift - 19f)).coerceIn(0f, 1f)
        if (high <= WIDE + shift + 0.5f || stage == Stage.Big) shrinking = false
        val big = if (shrinking || stage == Stage.Big || (going && awayFrom == Stage.Big)) ((high - WIDE - shift) / (BIG - WIDE)).coerceIn(0f, 1.06f) else 0f
        // The pill: a small picture on one side of the camera, a ring on the other.
        val tiny = (if (open) 0f else if (folded) come(foldAt + 0.16f, 0.15f) else come(0.12f, 0.15f) * leave(wideAt + 0.02f, 0.12f)) *
            leave(awayAt, 0.09f) * show
        if (tiny > 0.01f && ring) {
            val said = come(markAt, 0.22f)
            val size = 4.6f + 1.1f * said
            if (said < 1f) pen.ring(MID + 32f, 13.2f, size, 1.7f, lit, ACCENT, tiny * (1f - said))
            if (said > 0f) {
                val colour = if (good) GREEN else RED
                pen.ring(MID + 32f, 13.2f, size, 1.7f, 1f, colour, tiny * said)
                val strokes = if (good) floatArrayOf(-2.5f, 0.2f, -0.8f, 1.9f, -0.8f, 1.9f, 2.6f, -1.8f) else floatArrayOf(-1.9f, -1.9f, 1.9f, 1.9f, 1.9f, -1.9f, -1.9f, 1.9f)
                for (i in 0..1) {                                    // written, one stroke after the other
                    val k = come(markAt + 0.14f + 0.1f * i, 0.13f)
                    val (x1, y1, x2, y2) = strokes.toList().subList(i * 4, i * 4 + 4)
                    if (k > 0f) pen.line(MID + 32f + x1, 13.2f + y1, MID + 32f + mix(x1, x2, k), 13.2f + mix(y1, y2, k), 1.6f, colour, tiny)
                }
            }
        }
        // The card: its name, what is going on, and how far it is.
        val words = come(wideAt + 0.14f, 0.2f) * leave(foldAt, 0.09f) * leave(bigAt - 0.02f, 0.07f) * leave(awayAt, 0.09f) * show
        if (words > 0.01f) {
            pen.text(name, 54f, 37f + shift, 8.6f, TEXT, words, true, -1, 116f)
            pen.text(line, 54f, 48f + shift, 7.2f, MUTED, words, false, -1, 116f)
            val bar = words * leave(doneAt, 0.2f)
            if (bar > 0.01f) {
                pen.fill(54f, 56f + shift, 170f, 58.5f + shift, 1.25f, WHITE, 0.16f * bar)
                if (lit > 0.01f) pen.fill(54f, 56f + shift, 54f + 116f * lit, 58.5f + shift, 1.25f, ACCENT, bar)
            }
        }
        val act = come(buttonsAt + 0.14f, 0.22f) * leave(awayAt, 0.09f) * show
        if (act > 0.01f) buttons.forEachIndexed { i, one ->
            val s = spot(i)
            val dy = (1f - act) * 6f
            pen.fill(s.left, s.top + dy, s.right, s.bottom + dy, 10.5f, if (one.primary) ACCENT else WHITE, if (one.primary) act else 0.13f * act)
            pen.text(one.label, (s.left + s.right) / 2, (s.top + s.bottom) / 2 - 0.3f + dy, 7.8f,
                if (one.primary) ON_ACCENT else if (one.warn) RED else TEXT, act, true, 0, s.right - s.left - 6f)
        }
        // The picture travels through all of it.
        val pill = Place(MID - 32f, 13.2f, 5.5f, 5.5f, 2.5f)
        val card = Place(31f, 43f + shift, 16f, 16f, 7f)
        val full = Place(MID, 70f + shift, 79f, 43f, 14f)
        var at = mix(pill, card, smooth(mid))
        at = mix(at, full, smooth(min(1f, big)) + max(0f, big - 1f))
        var alpha = if (open) 1f else come(0.08f, 0.12f)
        if (going) {
            val k = if (still) 1f else smooth((now - awayAt) / 0.30f)
            at = mix(when (awayFrom) { Stage.Big -> full; Stage.Wide -> card; else -> pill }, Place(MID, 13.5f, 3f, 3f, 3f), k)
            alpha *= 1f - smooth((k - 0.75f) / 0.25f)
        }
        // Never outside the island it sits in.
        val hw = min(at.hw, wide / 2 - 5f)
        val hh = min(at.hh, min(high, bottom - top) / 2 - 4f)
        if (alpha * show <= 0.01f || hw < 0.5f || hh < 0.5f) return
        val cx = at.cx.coerceIn(MID - wide / 2 + hw, MID + wide / 2 - hw)
        val cy = min(at.cy, bottom - hh - min(5f, high / 5)).coerceAtLeast(top + hh)
        val round = min(at.rad, min(hw, hh))
        if (hasPicture) pen.picture(cx - hw, cy - hh, cx + hw, cy + hh, round, alpha * show, if (done) 1f else lit)
        else {
            pen.fill(cx - hw, cy - hh, cx + hw, cy + hh, round, RAISED, alpha * show)
            val big1 = ((hw - 9f) / 6f).coerceIn(0f, 1f)
            if (badge.length <= 2) pen.text(badge, cx, cy, min(hh * 1.35f, 13f), TEXT, alpha * show, true, 0, 2 * hw)       // how many: fits the pill too
            else if (big1 > 0f) pen.text(badge, cx, cy, 6.6f, MUTED, alpha * show * big1, true, 0, 2 * hw - 4f)
        }
    }

    companion object {
        const val SCREEN = 186f
        const val MID = SCREEN / 2
        const val TOP = 4f                 // where the island starts, over the camera
        const val CARD = SCREEN - 12f
        const val CONTENT = 27f            // the highest thing in an open card: the photo's top edge
        private const val WIDE = 62f
        private const val BIG = 143f
        private const val PILL = 0.65f     // seconds as a pill before it opens
        private const val NEVER = 1e9f
        /**
         * About where the camera is, from what the phone says: its middle x, middle y and width. An outline that stands
         * free is the camera itself. One that reaches up to the edge is only a box around it, often with room to spare
         * below, so there its own middle is the better guess.
         */
        fun camera(l: Float, t: Float, r: Float, b: Float): FloatArray {
            val d = min(r - l, b - t)
            return floatArrayOf((l + r) / 2, if (t > 0.5f) b - d / 2 else (t + b) / 2, d)
        }
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val RAISED = 0xFF1E1E25.toInt()
        const val TEXT = 0xFFF4F4F6.toInt()
        const val MUTED = 0xFF9B9BA5.toInt()
        const val ACCENT = 0xFF4CC9F0.toInt()
        const val ON_ACCENT = 0xFF031018.toInt()
        const val RED = 0xFFFF6961.toInt()
        const val GREEN = 0xFF30D158.toInt()
    }
}
