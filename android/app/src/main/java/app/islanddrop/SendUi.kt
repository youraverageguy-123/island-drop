package app.islanddrop

import android.app.Notification
import android.os.Handler
import android.os.Looper
import app.islanddrop.core.Pretty
import app.islanddrop.core.RateMeter
import app.islanddrop.core.TransferControl

/**
 * How one send is shown, whichever way it goes: its line in the history, the progress on the app's screens and the
 * quiet notification. In the list right away as "Sending…", then "Delivered" once the PC has it.
 */
class SendUi(private val service: IslandService, val key: String, private val name: String, private val mime: String,
             private val size: Long, private val text: String?, private val batch: String?, private val index: Int) {
    val control = TransferControl()
    private val rate = RateMeter()
    private val main = Handler(Looper.getMainLooper())
    private val history = Stores.history(service)
    private val n = service.notifId(key)
    private val title = if (text != null) text.take(80) else name
    private var lastPost = 0L
    private var shown = false

    init { service.sending[key] = control }

    /** Adds it to the history (a send restored after a restart is there already). */
    fun added() {
        runCatching {
            history.add(ReceivedHistory.Entry(key, name, size, mime, System.currentTimeMillis(), null, null,
                text?.take(ReceivedHistory.TEXT_MAX), dir = "out", status = "sending"))
        }
    }

    private fun state(phase: IslandState.Phase) =
        IslandState.Transfer(key, batch, title, mime, outgoing = true, total = size, index = index, phase = phase)

    fun sending() {
        shown = true
        IslandState.transfer(key) { it?.copy(phase = IslandState.Phase.Running) ?: state(IslandState.Phase.Running) }
        mark("sending")
        post("Sending to your PC…", 0f, true)
    }

    fun progress(sent: Long, waiting: Boolean) {
        val now = System.currentTimeMillis()
        rate.add(now, sent)
        if (now - lastPost <= 500 && sent != size) return
        lastPost = now
        val pct = if (size > 0) (sent * 100 / size) else 100
        val left = rate.secondsLeft(sent, size)
        IslandState.transfer(key) {
            it?.copy(done = sent, bytesPerSec = rate.bytesPerSec, secondsLeft = left,
                phase = if (waiting) IslandState.Phase.Waiting else IslandState.Phase.Running)
        }
        post(if (waiting) "$pct% · waiting for the PC to catch up"
             else listOf("Sending to your PC · $pct%", Pretty.progressLine(rate.bytesPerSec, left))
                 .filter { it.isNotEmpty() }.joinToString(" · "), if (size > 0) sent.toFloat() / size else 1f, true)
    }

    /** Not a failure: it goes by itself later, so nothing stays on screen except the history's line. */
    fun waitingForPc() {
        mark("waiting")
        IslandState.remove(key)
        if (shown) Notices.nm(service).cancel(n)
        shown = false
        IslandState.batchResult(state(IslandState.Phase.Waiting).copy(message = "Sends by itself when your PC is back"))
    }

    fun delivered() { mark("delivered"); ended(IslandState.Phase.Done, null, "On your PC ✓") }
    fun onRelay(msgId: String) { Stores.sentBack.sent(msgId, key); mark("sent", msgId); ended(IslandState.Phase.Done, null, "Sent to your PC ✓") }
    fun cancelled() { mark("cancelled"); ended(IslandState.Phase.Cancelled, "Cancelled", "Cancelled") }
    fun failed(why: String) { mark("failed"); ended(IslandState.Phase.Failed, why, "Couldn't send: $why") }

    private fun mark(status: String, msgId: String? = null) {
        runCatching { history.update(key) { it.copy(status = status, msgId = msgId ?: it.msgId) } }
    }

    private fun ended(phase: IslandState.Phase, message: String?, notice: String) {
        IslandState.transfer(key) {
            (it ?: state(phase)).let { t -> t.copy(phase = phase, message = message, done = if (phase == IslandState.Phase.Done) size else t.done) }
        }
        IslandState.transfers.value[key]?.let { IslandState.batchResult(it) }
        main.postDelayed({ IslandState.remove(key) }, 5_000)
        service.sending.remove(key)
        if (shown || phase == IslandState.Phase.Failed) post(notice, 1f, false)
    }

    private fun post(line: String, fraction: Float, ongoing: Boolean) {
        val b = Notification.Builder(service, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle(name)
            .setContentText(line)
            .setContentIntent(Notices.openApp(service))
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
        if (ongoing) {
            b.setProgress(1000, (fraction * 1000).toInt(), false)
            b.addAction(Notification.Action.Builder(null, "Cancel", Notices.serviceAction(service, IslandService.ACTION_CANCEL_SEND, key, n)).build())
        } else {
            b.setTimeoutAfter(6_000)
        }
        Notices.nm(service).notify(n, b.build())
    }
}
