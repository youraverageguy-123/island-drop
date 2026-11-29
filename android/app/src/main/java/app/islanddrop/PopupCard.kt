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
 * The small AirDrop-style card at the top of the screen. Never takes focus; tapping anywhere else or swiping it
 * up hides it (the transfer carries on). All methods may be called from any thread.
 */
class PopupCard(private val context: Context, private val onPause: () -> Unit, private val onDecline: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(WindowManager::class.java)
    private val dp = context.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private lateinit var title: TextView
    private lateinit var name: TextView
    private lateinit var sub: TextView
    private lateinit var bar: ProgressBar
    private lateinit var pause: TextView
    private lateinit var decline: TextView
    private lateinit var buttons: LinearLayout
    @Volatile var visible = false
        private set

    private fun px(v: Float) = (v * dp).toInt()

    private fun button(text: String, color: Int, click: () -> Unit) = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(px(12f), px(10f), px(12f), px(10f))
        background = GradientDrawable().apply { cornerRadius = 14 * dp; setColor(0xFF2A2A33.toInt()) }
        filterTouchesWhenObscured = true          // no taps through another app's overlay (tapjacking)
        setOnClickListener { click() }
    }

    fun show(titleText: String, nameText: String, subText: String) = main.post {
        if (root != null) return@post
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18f), px(14f), px(18f), px(16f))
            background = GradientDrawable().apply { cornerRadius = 26 * dp; setColor(0xF51A1A20.toInt()); setStroke(px(1f), 0xFF2E2E38.toInt()) }
            elevation = 12 * dp
        }
        title = TextView(context).apply { text = titleText; setTextColor(0xFF9B9BA5.toInt()); textSize = 12f; typeface = Typeface.DEFAULT_BOLD; isAllCaps = true }
        name = TextView(context).apply {
            text = nameText; setTextColor(0xFFF4F4F6.toInt()); textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        sub = TextView(context).apply { text = subText; setTextColor(0xFF9B9BA5.toInt()); textSize = 13f }
        bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; isIndeterminate = false }
        pause = button("Pause", 0xFFF4F4F6.toInt()) { onPause() }
        decline = button("Decline", 0xFFFF453A.toInt()) { onDecline() }
        buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pause, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(8f) })
            addView(decline, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        card.addView(title)
        card.addView(name)
        card.addView(sub)
        card.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(8f)).apply { topMargin = px(10f) })
        card.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(12f) })

        var downY = 0f
        card.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> { hide(); true }               // tap anywhere else: hide, keep receiving
                MotionEvent.ACTION_DOWN -> { downY = ev.rawY; false }
                MotionEvent.ACTION_MOVE -> { if (downY - ev.rawY > 40 * dp) hide(); false }   // swipe up
                else -> false
            }
        }
        val params = WindowManager.LayoutParams(
            context.resources.displayMetrics.widthPixels - px(24f),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = px(40f)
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

    /** Final state (saved / declined / failed): no buttons, hides itself after `afterMs`. */
    fun finish(subText: String, afterMs: Long) = main.post {
        if (root == null) return@post
        sub.text = subText
        bar.progress = 1000
        buttons.visibility = View.GONE
        main.postDelayed({ hide() }, afterMs)
    }

    fun hide() = main.post {
        val card = root ?: return@post
        root = null
        visible = false
        card.animate().translationY(-300 * dp).alpha(0f).setDuration(220).withEndAction {
            runCatching { wm.removeView(card) }
        }.start()
    }
}
