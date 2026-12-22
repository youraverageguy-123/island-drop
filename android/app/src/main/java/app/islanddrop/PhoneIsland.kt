package app.islanddrop

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import app.islanddrop.core.IslandMotion
import app.islanddrop.core.IslandPen
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The phone's own island, over whatever is on screen: a file from the PC comes out of the camera as a pill, opens
 * into a card, and goes back in. While something long arrives it folds back to the pill. Never takes focus; swiping it
 * up or to a side sends it away and the transfer carries on. Tapping the card while something arrives brings Pause and Decline. There is one island: the newest
 * file has it, and what an older one still says goes to its notification only.
 * All methods may be called from any thread.
 */
class PhoneIsland(private val context: Context, private val onPause: () -> Unit, private val onDecline: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    private fun mine(act: IslandView.() -> Unit) { main.post { shown?.takeIf { it.owner === this }?.act() } }

    /** `brief`: folds to the pill soon, and stays one. */
    fun show(name: String, line: String, badge: String, picture: Bitmap?, brief: Boolean = false) {
        main.post {
            val view = shown ?: IslandView(context).takeIf { it.attach() }?.also { shown = it } ?: return@post
            view.take(this, name, line, badge, picture, onPause, onDecline, brief)
        }
    }

    /** A question with its answers; left alone it goes after `afterMs`. */
    fun ask(name: String, line: String, badge: String, answers: List<Pair<String, () -> Unit>>, afterMs: Long) {
        show(name, line, badge, null)
        mine { noRing() }
        offer(line, answers, afterMs)
    }

    fun rename(name: String, badge: String) = mine { rename(name, badge) }
    /** Several files are over: a tick or a cross in the pill, and it goes. */
    fun mark(ok: Boolean, said: String) = mine { ended(ok, said) }
    fun close() = mine { tuck() }

    fun update(line: String, fraction: Float, paused: Boolean) = mine { progress(line, fraction, paused) }
    fun thumbnail(bitmap: Bitmap?) = mine { if (bitmap != null) picture(bitmap) }

    /** It's over (declined, failed, copied): says so, and goes after `afterMs`. */
    fun finish(line: String, afterMs: Long) = offer(line, emptyList(), afterMs)

    /** Says something else instead of what it offered; [otherwise] if it is no longer on screen. */
    fun replace(line: String, afterMs: Long, otherwise: () -> Unit) = main.post {
        if (shown?.replaced(this, line, afterMs) != true) otherwise()
    }

    /** It's here, with buttons. A press also tucks the island away. */
    fun offer(line: String, actions: List<Pair<String, () -> Unit>>, afterMs: Long) = mine { finished(line, actions, afterMs) }

    companion object {
        @SuppressLint("StaticFieldLeak")     // the service's context, and gone when the island is
        private var shown: IslandView? = null
        internal fun closed(view: IslandView) { if (shown === view) shown = null }
    }
}

/** The window the island lives in. Main thread only. */
@SuppressLint("ViewConstructor")
internal class IslandView(context: Context) : FrameLayout(context) {
    var owner: PhoneIsland? = null
        private set
    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics = context.resources.displayMetrics
    private val across: Float
    private val unit: Float
    private val middle: Float      // the camera's middle, across the screen
    private val top: Float
    private val shift: Float
    private val hole: Float
    private val place = IntArray(2)
    private var motion: IslandMotion
    private val pen = CanvasPen()
    private var last = 0L
    private var paused = false
    private var controls = false
    private var brief = false
    private var ending: Boolean? = null       // several files: how they ended
    private var shownAt = 0L
    private var over = false
    private var presses: List<() -> Unit> = emptyList()
    private var pauseTap: () -> Unit = {}
    private var declineTap: () -> Unit = {}
    private val timer = Handler(Looper.getMainLooper())
    private val params: WindowManager.LayoutParams

    init {
        setWillNotDraw(false)
        @SuppressLint("InternalInsetResource", "DiscouragedApi")
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) resources.getDimension(id) else 24f * metrics.density
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val whole = android.graphics.Point().also { @Suppress("DEPRECATION") display?.getRealSize(it) }
        val screen = if (whole.x > 0) whole.x.toFloat() else metrics.widthPixels.toFloat()
        across = min(screen, 480f * metrics.density)       // on a tablet: no wider than a phone
        unit = across / IslandMotion.SCREEN
        // Around the camera when it is in the middle of the top edge; otherwise where a camera would be.
        val cut = display?.cutout
        val box = cut?.boundingRectTop?.takeIf { !it.isEmpty && abs(it.exactCenterX() - screen / 2f) < screen * 0.1f }?.let { RectF(it) }
        if (box != null && Build.VERSION.SDK_INT >= 31) {      // its real outline, where the phone tells
            val exact = RectF()
            @Suppress("DEPRECATION") cut.cutoutPath?.computeBounds(exact, true)
            if (!exact.isEmpty && RectF(box).apply { inset(-3f, -3f) }.contains(exact)) box.set(exact)
        }
        val cam = box?.let { IslandMotion.camera(it.left, it.top, it.right, it.bottom) }
        middle = cam?.get(0) ?: (screen / 2)
        top = max(1.5f * metrics.density, (cam?.get(1) ?: (bar / 2)) - 9.5f * unit)       // around the camera, all of it on the screen
        hole = if (cam == null) 10f else (cam[2] / unit + 1.5f).coerceIn(5f, 17f)
        val clear = max(bar, box?.bottom ?: 0f) + 3f * metrics.density      // the status bar is drawn over the island
        shift = max(0f, (clear - top) / unit - (IslandMotion.CONTENT - IslandMotion.TOP))
        motion = newMotion(null)
        params = WindowManager.LayoutParams(
            across.toInt(), windowHeight(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            title = "Island"
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
        }
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun newMotion(from: IslandMotion?) = IslandMotion(shift, !ValueAnimator.areAnimatorsEnabled(), from, hole, top / unit)
    private fun windowHeight() = (top + motion.room * unit).toInt()

    fun attach(): Boolean = runCatching { wm.addView(this, params) }.isSuccess

    fun take(who: PhoneIsland, name: String, line: String, badge: String, bitmap: Bitmap?, pause: () -> Unit, decline: () -> Unit, short: Boolean) {
        timer.removeCallbacksAndMessages(null)
        motion = newMotion(if (owner == null) null else motion)
        owner = who
        motion.name = name
        motion.badge = badge
        pauseTap = pause
        declineTap = decline
        paused = false
        controls = false
        over = false
        brief = short
        ending = null
        shownAt = SystemClock.uptimeMillis()
        flown = false
        dragX = 0f
        dragY = 0f
        alpha = 1f
        pen.bitmap = null
        if (bitmap != null) picture(bitmap)
        buttons(emptyList(), emptyList())
        say(line, aloud = true)
        rest()
    }

    /** What happens when it is left alone: while something arrives it folds up, when that is over it goes. */
    private fun rest(ms: Long = if (over) leaveMs else if (brief) 2200L else 4500L) {
        timer.removeCallbacksAndMessages(null)
        val good = ending
        if (good != null && !motion.marked) {           // seen for a moment as a card at least, then as a pill with its tick
            val wait = if (motion.folded) 0L else max(200L, shownAt + 1900L - SystemClock.uptimeMillis())
            timer.postDelayed({ motion.fold(); motion.mark(good); next(); rest() }, wait)
        } else if (over) timer.postDelayed({ tuck() }, ms)
        else if (!controls) timer.postDelayed({ motion.fold(); next() }, ms)
    }

    fun noRing() { motion.ring = false }
    fun rename(name: String, badge: String) {
        if (over || motion.going) return
        motion.name = name
        motion.badge = badge
        next()
    }
    fun ended(ok: Boolean, said: String) {
        if (motion.going) return
        over = true
        overAt = SystemClock.uptimeMillis()
        ending = ok
        controls = false
        buttons(emptyList(), emptyList())
        if (ok) motion.receive(1f)
        say(said, aloud = true)
        leaveMs = if (ok) 1700L else 3200L
        if (!held) rest()
    }

    private fun say(line: String, aloud: Boolean) {
        motion.line = line
        if (aloud) contentDescription = "Island. ${motion.name}. $line"        // not every percent, for a screen reader
        next()
    }

    fun progress(line: String, fraction: Float, isPaused: Boolean) {
        if (over || motion.going) return
        motion.receive(fraction)
        val turned = isPaused != paused
        if (turned) {
            paused = isPaused
            if (isPaused) { controls = true; motion.unfold() }
            showControls()
            rest()
        }
        say(line, aloud = turned)
    }

    fun picture(bitmap: Bitmap) {
        pen.bitmap = bitmap
        motion.hasPicture = true
        next()
    }

    fun finished(line: String, actions: List<Pair<String, () -> Unit>>, afterMs: Long) {
        if (motion.going) return
        over = true
        overAt = SystemClock.uptimeMillis()
        if (actions.isEmpty()) motion.hasPicture = false        // declined or failed: no photo to show large
        else motion.receive(1f)
        motion.finish()
        motion.unfold()
        buttons(actions.mapIndexed { i, a -> IslandMotion.Button(a.first, primary = i == 0) }, actions.map { a -> { a.second(); tuck() } })
        say(line, aloud = true)
        leaveMs = afterMs
        if (!held) rest()
    }

    fun replaced(by: PhoneIsland, line: String, afterMs: Long): Boolean {
        if (motion.going || owner !== by) return false
        over = true
        overAt = SystemClock.uptimeMillis()
        motion.plain()
        motion.unfold()
        buttons(emptyList(), emptyList())
        say(line, aloud = true)
        leaveMs = afterMs
        if (!held) rest()
        return true
    }

    private fun showControls() = if (!controls) buttons(emptyList(), emptyList()) else buttons(
        listOf(IslandMotion.Button(if (paused) "Resume" else "Pause"), IslandMotion.Button("Decline", warn = true)),
        listOf({ pauseTap() }, { declineTap() }),
    )

    private fun buttons(list: List<IslandMotion.Button>, press: List<() -> Unit>) {
        motion.offer(list)
        presses = press
        removeAllViews()
        // The buttons are drawn with the island; these make them pressable, and speakable for TalkBack.
        list.forEachIndexed { i, one ->
            val hit = object : View(context) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    info.className = Button::class.java.name
                }
            }
            hit.contentDescription = one.label
            hit.filterTouchesWhenObscured = true          // no taps through another app's overlay (tapjacking)
            hit.setOnClickListener { presses.getOrNull(i)?.invoke() }
            addView(hit)
        }
        placeButtons()
        next()
    }

    private fun placeButtons() {
        for (i in 0 until childCount) {
            val s = motion.spot(i)
            getChildAt(i).layoutParams = LayoutParams(((s.right - s.left) * unit).toInt(), ((s.bottom - s.top) * unit).toInt()).apply {
                leftMargin = (s.left * unit + middle - across / 2 - place[0]).toInt()
                topMargin = (top + (s.top - IslandMotion.TOP) * unit).toInt() - place[1]
            }
        }
    }

    fun tuck() {
        if (motion.going) return
        timer.removeCallbacksAndMessages(null)
        removeAllViews()
        motion.away()
        next()
    }

    private fun next() = postInvalidateOnAnimation()

    /** The window is only as tall as the island, and takes touches only where the island is: the app stays usable. */
    private fun fitWindow() {
        val h = windowHeight()
        if (abs(h - params.height) >= 2) {
            params.height = h
            runCatching { wm.updateViewLayout(this, params) }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val half = motion.width * unit / 2 + 4f * metrics.density
            val x = middle - place[0]
            touch.set((x - half).toInt(), 0, (x + half).toInt(), h)
            if (touch != touchNow) { touchNow.set(touch); rootSurfaceControl?.setTouchableRegion(Region(touch)) }
        }
    }
    private val touch = android.graphics.Rect()
    private val touchNow = android.graphics.Rect()

    // Where a finger has moved it. Let go, it springs back or flies on.
    private var dragX = 0f
    private var dragY = 0f
    private var held = false
    private var moved = false
    private var flown = false
    private var leaveMs = 0L
    private var overAt = 0L
    private var speed: VelocityTracker? = null

    private fun settle(dt: Float) {
        if (held) return
        val to = if (flown) (if (dragX < 0f) -across else across) * 1.05f else 0f
        val k = 1f - kotlin.math.exp(-(if (flown) 16f else 20f) * dt)
        dragX += (to - dragX) * k
        if (!motion.going) dragY -= dragY * k           // swiped away: on from where the finger let go
        if (!flown && abs(dragX) < 0.5f && abs(dragY) < 0.5f) { dragX = 0f; dragY = 0f }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0f else ((now - last) / 1000f).coerceIn(0f, 1f / 30f)
        last = now
        val was = motion.stage
        motion.step(dt)
        settle(dt)
        alpha = (1f - abs(dragX) / across * 0.8f).coerceIn(0f, 1f)
        val wasX = place[0]
        val wasY = place[1]
        getLocationOnScreen(place)          // where the window really is: the drawing is placed on the screen, not in the window
        if (wasX != place[0] || wasY != place[1]) post { placeButtons() }
        canvas.save()
        canvas.translate(middle - across / 2 - place[0] + dragX, top - place[1] + dragY)
        canvas.scale(unit, unit)
        canvas.translate(0f, -IslandMotion.TOP)
        pen.canvas = canvas
        motion.draw(pen)
        canvas.restore()
        post {
            if (motion.gone || (flown && abs(dragX) > across * 0.97f)) {
                close()
            } else {
                if (motion.stage != was) placeButtons()
                fitWindow()
            }
        }
        if (motion.moving || flown || (!held && (dragX != 0f || dragY != 0f))) next()
    }

    private fun close() {
        timer.removeCallbacksAndMessages(null)
        PhoneIsland.closed(this)
        if (isAttachedToWindow) runCatching { wm.removeView(this) }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        if (newConfig?.orientation == Configuration.ORIENTATION_LANDSCAPE) close()        // the camera is elsewhere now; the notification stays
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        PhoneIsland.closed(this)
    }

    private var downX = 0f
    private var downY = 0f
    private fun down(ev: MotionEvent) {
        downX = ev.rawX - dragX
        downY = ev.rawY - dragY
        moved = false
        held = true
        speed?.recycle()
        speed = VelocityTracker.obtain()
        timer.removeCallbacksAndMessages(null)          // it doesn't leave under a finger
    }

    private fun drags(ev: MotionEvent): Boolean =
        max(abs(ev.rawX - downX), abs(ev.rawY - downY)) > ViewConfiguration.get(context).scaledTouchSlop

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {          // a swipe that starts on a button is a swipe
        if (motion.going || flown) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> down(ev)
            MotionEvent.ACTION_MOVE -> if (drags(ev)) { moved = true; return true }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release(0f, 0f)      // the button has it
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {        // busy elsewhere: out of the way, but still there while it receives
            if (over) { if (SystemClock.uptimeMillis() - overAt > 2500L) tuck() }        // the app is in use: give it a moment to be seen
            else if (!paused && !motion.folded) {
                if (controls) { controls = false; showControls() }
                motion.fold()
                next()
            }
            return false
        }
        if (motion.going || flown) return true
        // The finger's own speed, on the screen (the view doesn't move, but a window may).
        speed?.let { v -> MotionEvent.obtain(ev).let { it.setLocation(ev.rawX, ev.rawY); v.addMovement(it); it.recycle() } }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (!held) down(ev)
            MotionEvent.ACTION_MOVE -> {
                if (!moved && drags(ev)) moved = true
                if (moved) {
                    dragX = ev.rawX - downX
                    dragY = (ev.rawY - downY).let { if (it > 0f) it * 0.15f else it }        // down there is nothing: it only gives a little
                    next()
                }
            }
            MotionEvent.ACTION_UP -> {
                speed?.computeCurrentVelocity(1000)
                release(speed?.xVelocity ?: 0f, speed?.yVelocity ?: 0f)
                if (!moved) performClick()
            }
            MotionEvent.ACTION_CANCEL -> release(0f, 0f)
        }
        return true
    }

    private fun release(vx: Float, vy: Float) {
        held = false
        speed?.recycle()
        speed = null
        val far = 700f * metrics.density
        when {
            !moved -> rest()
            abs(dragX) > abs(dragY) && (abs(dragX) > across * 0.25f || (abs(vx) > far && vx * dragX > 0f)) -> {
                flown = true
                removeAllViews()
            }
            dragY < -16f * metrics.density || (dragY < 0f && vy < -far) -> tuck()
            else -> rest(if (over) 3000L else 4500L)
        }
        next()
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (over || motion.going || flown) return true
        if (motion.folded) motion.unfold()          // the pill opens; the open card brings its controls
        else {
            controls = paused || !controls
            showControls()
        }
        rest()
        next()
        return true
    }
}

/** Draws the island with Android's canvas. */
private class CanvasPen : IslandPen {
    lateinit var canvas: Canvas
    var bitmap: Bitmap? = null
        set(value) {
            field = value
            shader = value?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        }
    private var shader: BitmapShader? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picturePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val type = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val heavy = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val box = RectF()
    private val path = Path()
    private val fit = Matrix()

    private fun colour(argb: Int, alpha: Float) = (argb and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24)

    override fun fill(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float) {
        paint.style = Paint.Style.FILL
        paint.color = colour(argb, alpha)
        box.set(l, t, r, b)
        canvas.drawRoundRect(box, rad, rad, paint)
    }

    override fun rim(l: Float, t: Float, r: Float, b: Float, rad: Float, argb: Int, alpha: Float, width: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = colour(argb, alpha)
        box.set(l, t, r, b)
        canvas.drawRoundRect(box, rad, rad, paint)
    }

    override fun picture(l: Float, t: Float, r: Float, b: Float, rad: Float, alpha: Float, lit: Float) {
        val image = bitmap ?: return
        val s = max((r - l) / image.width, (b - t) / image.height)
        fit.setScale(s, s)
        fit.postTranslate((l + r - image.width * s) / 2, (t + b - image.height * s) / 2)
        shader?.setLocalMatrix(fit)
        picturePaint.shader = shader
        box.set(l, t, r, b)
        if (lit < 1f) {
            picturePaint.alpha = (alpha * 0.22f * 255f).toInt()
            canvas.drawRoundRect(box, rad, rad, picturePaint)
            canvas.save()
            canvas.clipRect(l, b - (b - t) * lit, r, b)
        }
        picturePaint.alpha = (alpha * 255f).toInt()
        canvas.drawRoundRect(box, rad, rad, picturePaint)
        if (lit < 1f) canvas.restore()
    }

    override fun ring(cx: Float, cy: Float, rad: Float, width: Float, part: Float, argb: Int, alpha: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = colour(IslandMotion.WHITE, 0.18f * alpha)
        canvas.drawCircle(cx, cy, rad, paint)
        paint.color = colour(argb, alpha)
        box.set(cx - rad, cy - rad, cx + rad, cy + rad)
        if (part > 0.005f) canvas.drawArc(box, -90f, 360f * part, false, paint)
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, argb: Int, alpha: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = colour(argb, alpha)
        canvas.drawLine(x1, y1, x2, y2, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    override fun text(s: String, x: Float, cy: Float, size: Float, argb: Int, alpha: Float, bold: Boolean, align: Int, room: Float) {
        // Laid out at 20 times the size: Android rounds the letters' places at very small sizes.
        type.textSize = size * 20f
        type.typeface = if (bold) heavy else Typeface.SANS_SERIF
        type.color = colour(argb, alpha)
        type.textAlign = if (align == 0) Paint.Align.CENTER else Paint.Align.LEFT
        val line = TextUtils.ellipsize(s, type, room * 20f, TextUtils.TruncateAt.MIDDLE).toString()
        canvas.save()
        canvas.translate(x, cy)
        canvas.scale(0.05f, 0.05f)
        canvas.drawText(line, 0f, -(type.ascent() + type.descent()) / 2f, type)
        canvas.restore()
    }

    override fun inside(l: Float, t: Float, r: Float, b: Float, rad: Float, draw: () -> Unit) {
        path.rewind()
        box.set(l, t, r, b)
        path.addRoundRect(box, rad, rad, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        draw()
        canvas.restore()
    }
}
