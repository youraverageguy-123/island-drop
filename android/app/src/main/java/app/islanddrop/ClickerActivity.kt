package app.islanddrop

import android.app.PendingIntent
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.islanddrop.core.Pointer
import app.islanddrop.ui.ClickerScreen
import app.islanddrop.ui.IslandTheme
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The slideshow on the PC: since when (by this phone's clock since it was switched on), and whether the PC can take clicks. */
object Clicker {
    data class Show(val since: Long, val behind: Boolean = false, val lost: Boolean = false)

    private val _show = MutableStateFlow<Show?>(null)
    val show: StateFlow<Show?> = _show

    /** To the PC, over the Wi-Fi connection only for the red dot. Set while the service runs. */
    @Volatile var tell: ((String, Map<String, Any?>) -> Boolean)? = null
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "clicker").apply { isDaemon = true } }
    private val spot = AtomicReference<Map<String, Any?>?>(null)
    private val queued = AtomicBoolean(false)

    /** False: the slideshow that was known already (the PC says it again when the connection is back). */
    fun began(seconds: Int): Boolean {
        val since = SystemClock.elapsedRealtime() - seconds.coerceIn(0, 86_400) * 1000L
        val same = _show.value?.let { kotlin.math.abs(it.since - since) < 8_000 } == true
        _show.value = if (same) _show.value?.copy(behind = false, lost = false) else Show(since)
        return !same
    }
    fun behind() { _show.value = _show.value?.copy(behind = true) }
    fun ended() { _show.value = null }

    fun click(next: Boolean) = sender.execute {
        val ok = tell?.invoke("click", mapOf("do" to if (next) "next" else "back")) == true
        _show.value = _show.value?.copy(behind = false, lost = !ok)
    }

    /** Only the newest place counts: a slow moment never leaves a queue of old ones. */
    fun point(x: Float, y: Float) {
        spot.set(mapOf("on" to true, "x" to (x * 1000).toInt() / 1000.0, "y" to (y * 1000).toInt() / 1000.0))
        flush()
    }
    fun letGo() { spot.set(mapOf("on" to false)); flush() }
    private fun flush() {
        if (!queued.compareAndSet(false, true)) return
        sender.execute { queued.set(false); spot.getAndSet(null)?.let { tell?.invoke("laser", it) } }
    }

    private var question: PhoneIsland? = null

    fun open(context: Context) = runCatching {
        context.startActivity(Intent(context, ClickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** Said no, or it's over. The app's Home keeps offering it as long as the slideshow runs. */
    fun notNow(context: Context) {
        Notices.nm(context).cancel(Notices.ID_CLICKER)
        question?.close()
        question = null
    }

    /** The PC hears that this phone is the clicker now. */
    fun taken() = sender.execute { tell?.invoke("clicker", mapOf("state" to "open")) }

    /** A slideshow began on the PC: asks whether this phone should be its clicker. Nothing opens by itself. */
    fun ask(service: IslandService) {
        val island = Prefs(service).popupOnHome && HomeScreen.showCardNow(service)
        val open = PendingIntent.getActivity(service, 13, Intent(service, ClickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        Notices.nm(service).notify(Notices.ID_CLICKER, Notification.Builder(service, if (island) Notices.CH_ACTIVITY else Notices.CH_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("You\u2019re presenting on your PC")
            .setContentText("Use this phone as the clicker?")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Use as clicker", open).build())
            .addAction(Notification.Action.Builder(null, "Not now", Notices.serviceAction(service, IslandService.ACTION_NO_CLICKER, "", 15)).build())
            .setAutoCancel(true)
            .build())
        if (island) question = PhoneIsland(service, {}, {}).apply {
            ask("You\u2019re presenting", "Use this phone as the clicker?", "PC", listOf(
                "Use as clicker" to { open(service); Unit }, "Not now" to { notNow(service) }), 10_000)
        }
    }
}

/** Next, Back, the time, and the red dot. Stays above the lock screen: it can do nothing but turn this slideshow's pages. */
class ClickerActivity : ComponentActivity(), SensorEventListener {
    private val sensors by lazy { getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private val turning by lazy { sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) }
    private var pointer: Pointer? = null
    private val now = FloatArray(9)
    private var sentAt = 0L
    private var pointing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Clicker.show.value == null) return finish()
        setShowWhenLocked(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Clicker.notNow(this)
        if (savedInstanceState == null) Clicker.taken()
        setContent { IslandTheme { ClickerScreen(tilts = turning != null, click = ::click, point = ::point, drag = ::drag, over = ::finish) } }
    }

    private fun click(next: Boolean) {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        Clicker.click(next)
    }

    private fun point(on: Boolean) {
        if (on == pointing) return
        pointing = on
        pointer = null
        if (on) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            if (turning != null) sensors.registerListener(this, turning, SensorManager.SENSOR_DELAY_GAME) else Clicker.point(0.5f, 0.5f)
        } else {
            sensors.unregisterListener(this)
            Clicker.letGo()
        }
    }

    /** Phones that can't feel turning: the finger moves the dot, 0 to 1 across the button. */
    private fun drag(x: Float, y: Float) { if (pointing && turning == null) Clicker.point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f)) }

    override fun onSensorChanged(event: SensorEvent) {
        if (!pointing) return
        SensorManager.getRotationMatrixFromVector(now, event.values)
        val p = pointer ?: Pointer(now.copyOf()).also { pointer = it }
        p.turn(now)
        val t = SystemClock.elapsedRealtime()
        if (t - sentAt < 24) return
        sentAt = t
        Clicker.point(p.x, p.y)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** The volume keys turn pages too, without looking at the phone. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) click(keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        return true
    }

    override fun onStop() { point(false); super.onStop() }
}
