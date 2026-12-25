package app.islanddrop

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import app.islanddrop.core.Ink
import app.islanddrop.core.Pen
import app.islanddrop.ui.IslandTheme
import app.islanddrop.ui.SignScreen
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** "Sign with your finger" on the PC: this phone is the pad, and the ink appears there while it is written. Nothing of it is kept. */
object Sign {
    data class Now(val id: String, val done: Boolean = false, val sent: Boolean = false, val lost: Boolean = false)

    private val _now = MutableStateFlow<Now?>(null)
    val now: StateFlow<Now?> = _now
    val pen = Pen()

    /** To the PC: on this Wi-Fi as often as needed; any way there is (a relay takes only two signals a second). Set while the service runs. */
    @Volatile var near: ((String, Map<String, Any?>) -> Boolean)? = null
    @Volatile var far: ((String, Map<String, Any?>) -> Boolean)? = null
    private val sender = Executors.newSingleThreadScheduledExecutor { Thread(it, "sign").apply { isDaemon = true } }
    private val queued = AtomicBoolean(false)
    private fun change(id: String, how: (Now) -> Now) { synchronized(this) { _now.value?.takeIf { it.id == id }?.let { _now.value = how(it) } } }

    /** The PC asks for a signature: straight to the pad if the phone is in use, else a notification that opens it. On the main thread. */
    fun ask(service: Context, id: String) {
        synchronized(this) { pen.forget(); _now.value = Now(id) }
        val open = Intent(service, SignActivity::class.java).putExtra(IslandService.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = HomeScreen.inUse(service) && android.provider.Settings.canDrawOverlays(service) && runCatching { service.startActivity(open) }.isSuccess
        if (!opened) {
            Notices.nm(service).notify(Notices.ID_SIGN, Notification.Builder(service, Notices.CH_INCOMING)
                .setSmallIcon(R.drawable.ic_stat_island)
                .setContentTitle("Your PC wants a signature")
                .setContentText("Tap to write it here")
                .setContentIntent(PendingIntent.getActivity(service, 16, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .setTimeoutAfter(120_000L)
                .build())
            say(id, "tap")
        }
    }
    fun opened(context: Context, id: String) { Notices.nm(context).cancel(Notices.ID_SIGN); say(id, "open") }

    /** The PC doesn't need it any more. */
    fun stopFromPc(context: Context, id: String) {
        if (_now.value?.id != id) return
        Notices.nm(context).cancel(Notices.ID_SIGN)
        forget(id)
    }
    private fun forget(id: String) = synchronized(this) { if (_now.value?.id == id) { _now.value = null; pen.forget() } }

    /** Some of it was lost on the way. */
    fun again(id: String) {
        if (_now.value?.id != id) return
        pen.again()
        change(id) { it.copy(sent = false) }
        flush(0)
    }

    fun wrote() = flush(24)
    fun wipe() { pen.wipe(); flush(24) }
    fun done(id: String) { pen.up(); change(id) { it.copy(done = true) }; flush(0) }

    /** Left without "Done": the PC keeps what it has. */
    fun closed(id: String) {
        if (_now.value?.let { it.id == id && !it.done } != true) return
        say(id, "closed")
        forget(id)
    }

    private fun say(id: String, state: String) = sender.execute { far?.invoke("signing", mapOf("id" to id, "state" to state)) }
    private fun flush(wait: Long) {
        if (queued.compareAndSet(false, true)) sender.schedule({ queued.set(false); runCatching { send() } }, wait, TimeUnit.MILLISECONDS)
    }

    private fun send() {
        val id = _now.value?.id ?: return
        while (true) {
            val p = pen.next(Ink.DOTS) ?: break
            val fields = Ink.fields(id, p)
            if (_now.value?.id != id) return
            val near = near?.invoke("ink", fields) == true
            if (!near && far?.invoke("ink", fields) != true) { change(id) { it.copy(lost = true) }; return flush(1_000) }
            pen.sent(p)
            change(id) { it.copy(lost = false) }
            if (!near) return flush(600)
        }
        if (_now.value?.let { it.done && !it.sent } != true) return
        val told = far?.invoke("signing", mapOf("id" to id, "state" to "done", "dots" to pen.dots)) == true
        change(id) { it.copy(sent = told, lost = !told) }
        if (!told) return flush(1_000)
        sender.schedule({ if (_now.value?.sent == true) forget(id) }, 30, TimeUnit.SECONDS)      // in case the PC missed some of it
    }
}

/** The pad. Opens only for a request of the paired PC that is still wanted. */
class SignActivity : ComponentActivity() {
    private val id = mutableStateOf("")
    private var over = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!take(intent)) return finish()
        setContent { IslandTheme { SignScreen(id.value, begun = ::hold, done = { Sign.done(id.value) }, over = { sent -> over = true; if (sent) thump(); finish() }) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!take(intent)) finish()
    }

    private fun take(intent: Intent): Boolean {
        val asked = intent.getStringExtra(IslandService.EXTRA_ID) ?: return false
        if (Sign.now.value?.let { it.id == asked && !it.done } != true) return false
        id.value = asked
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR      // turns with the phone, also where auto-rotate is off
        Sign.opened(this, asked)
        return true
    }

    /** From the first line on the paper stays as it lies. */
    private fun hold() { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED }
    private fun thump() { window.decorView.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        if (!over) Sign.closed(id.value)
        finish()
    }
}
