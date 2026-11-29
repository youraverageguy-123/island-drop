package app.islanddrop

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.graphics.Bitmap
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Is the phone showing the home screen (or Island itself) right now? Needs "Usage access". */
object HomeScreen {
    fun hasUsageAccess(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    fun canPopUp(context: Context): Boolean = Settings.canDrawOverlays(context) && hasUsageAccess(context)

    private fun launchers(context: Context): Set<String> =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()

    private fun foregroundPackage(context: Context): String? {
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 6 * 3600_000L, now)
        val e = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = e.packageName
        }
        return last
    }

    /** True on the (unlocked, screen-on) home screen or inside Island: the card is used there. */
    fun showCardNow(context: Context): Boolean {
        if (!canPopUp(context)) return false
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (!power.isInteractive || keyguard.isKeyguardLocked) return false
        val fg = runCatching { foregroundPackage(context) }.getOrNull() ?: return false
        return fg == context.packageName || fg in launchers(context)
    }
}

/**
 * The small Island-style card at the top of the screen. Never takes focus; tapping anywhere else or swiping it
 * up hides it (the transfer carries on). After a file arrives it offers Copy / Open for a few seconds.
 * All methods may be called from any thread.
 */
class PopupCard(private val context: Context, private val onPause: () -> Unit, private val onDecline: () -> Unit) {
    private companion object {
        const val BLACK = 0xF2000000.toInt()
        const val STROKE = 0xFF26262E.toInt()
        const val RAISED = 0xFF1E1E25.toInt()
        const val TEXT = 0xFFF4F4F6.toInt()
        const val MUTED = 0xFF9B9BA5.toInt()
        const val ACCENT = 0xFF4CC9F0.toInt()
        const val RED = 0xFFFF453A.toInt()
        const val ON_ACCENT = 0xFF031018.toInt()
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private val dp = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private lateinit var title: TextView
    private lateinit var name: TextView
    private lateinit var sub: TextView
    private lateinit var bar: ProgressBar
    private lateinit var thumb: ImageView
    private lateinit var badge: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var pause: TextView
    private var hideAt: Runnable? = null
    @Volatile var visible = false
        private set

    private fun px(v: Float) = (v * dp).toInt()

    private fun pill(text: String, fill: Int, color: Int, click: () -> Unit) = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(px(14f), px(11f), px(14f), px(11f))
        background = GradientDrawable().apply { cornerRadius = 999 * dp; setColor(fill) }
        filterTouchesWhenObscured = true          // no taps through another app's overlay (tapjacking)
        setOnClickListener { click() }
    }

    private fun setButtons(list: List<Triple<String, Boolean, () -> Unit>>) {
        buttons.removeAllViews()
        list.forEachIndexed { i, (label, primary, click) ->
            val b = pill(label, if (primary) ACCENT else RAISED, if (primary) ON_ACCENT else TEXT, click)
            buttons.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i < list.size - 1) marginEnd = px(8f)
            })
        }
        buttons.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    fun show(titleText: String, nameText: String, subText: String, ext: String = "") = main.post {
        if (root != null) return@post
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16f), px(14f), px(16f), px(16f))
            background = GradientDrawable().apply { cornerRadius = 30 * dp; setColor(BLACK); setStroke(px(1f), STROKE) }
            elevation = 16 * dp
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tile = FrameLayout(context).apply {
            background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(RAISED) }
            clipToOutline = true
        }
        badge = TextView(context).apply {
            text = ext.ifEmpty { "FILE" }.uppercase().take(4); setTextColor(MUTED); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        thumb = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        tile.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        tile.addView(thumb, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(px(12f), 0, 0, 0) }
        title = TextView(context).apply { text = titleText.uppercase(); setTextColor(ACCENT); textSize = 11f; typeface = Typeface.DEFAULT_BOLD }
        name = TextView(context).apply {
            text = nameText; setTextColor(TEXT); textSize = 16f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        sub = TextView(context).apply { text = subText; setTextColor(MUTED); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        texts.addView(title)
        texts.addView(name)
        texts.addView(sub)
        top.addView(tile, LinearLayout.LayoutParams(px(48f), px(48f)))
        top.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = false
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(RAISED)
        }
        buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        card.addView(top)
        card.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(6f)).apply { topMargin = px(12f) })
        card.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(12f) })
        pause = pill("Pause", RAISED, TEXT) { onPause() }
        buttons.addView(pause, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(8f) })
        buttons.addView(pill("Decline", RAISED, RED) { onDecline() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        var downY = 0f
        card.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { hide(); true }               // tap anywhere else: hide, keep receiving
                MotionEvent.ACTION_DOWN -> { downY = ev.rawY; true }                          // so MOVE arrives too
                MotionEvent.ACTION_MOVE -> { if (downY - ev.rawY > 40 * dp) hide(); true }    // swipe up
                else -> false
            }
        }
        val params = WindowManager.LayoutParams(
            context.resources.displayMetrics.widthPixels - px(20f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = px(36f)
        }
        runCatching { wm.addView(card, params) }.onFailure { return@post }
        root = card
        visible = true
        card.translationY = -300 * dp
        card.alpha = 0f
        card.animate().translationY(0f).alpha(1f).setDuration(320).start()
    }

    fun update(subText: String, fraction: Float, paused: Boolean) = main.post {
        if (root == null) return@post
        sub.text = subText
        bar.progress = (fraction * 1000).toInt()
        pause.text = if (paused) "Resume" else "Pause"
    }

    fun thumbnail(bitmap: Bitmap?) = main.post {
        if (root == null || bitmap == null) return@post
        thumb.setImageBitmap(bitmap)
        thumb.visibility = View.VISIBLE
        badge.visibility = View.GONE
    }

    /** Final state (declined / failed): no buttons, hides itself after `afterMs`. */
    fun finish(subText: String, afterMs: Long) = offer(subText, emptyList(), afterMs)

    /** Final state with buttons, e.g. Copy / Open for a saved file. A button press also hides the card. */
    fun offer(subText: String, actions: List<Pair<String, () -> Unit>>, afterMs: Long) = main.post {
        if (root == null) return@post
        sub.text = subText
        bar.progress = 1000
        setButtons(actions.mapIndexed { i, (label, click) -> Triple<String, Boolean, () -> Unit>(label, i == 0, { click(); hide() }) })
        hideAt?.let { main.removeCallbacks(it) }
        hideAt = Runnable { hide() }.also { main.postDelayed(it, afterMs) }
    }

    fun hide() = main.post {
        val card = root ?: return@post
        root = null
        visible = false
        hideAt?.let { main.removeCallbacks(it) }
        card.animate().translationY(-300 * dp).alpha(0f).setDuration(220).withEndAction {
            runCatching { wm.removeView(card) }
        }.start()
    }
}
