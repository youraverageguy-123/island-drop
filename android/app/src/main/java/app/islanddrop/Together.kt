package app.islanddrop

import android.os.Handler
import android.os.Looper
import app.islanddrop.core.Arrivals
import app.islanddrop.core.TransferControl

/**
 * Files the PC sent together, on the phone's island: it says once how many are coming, folds to a pill with one ring
 * for all of them, and ends in a green tick or a red cross. Swiped away, it stays away for all of them.
 * All methods may be called from any thread.
 */
class Together private constructor(private val service: IslandService, private val first: String) {
    private val sum = Arrivals()
    private val from = "From ${Prefs(service).pcName ?: "your PC"}"
    private val card = if (Prefs(service).popupOnHome && HomeScreen.showCardNow(service)) PhoneIsland(service, ::pause, ::declineAll) else null
    private var control: TransferControl? = null
    private var declined = false
    private var closed = false
    private val main = Handler(Looper.getMainLooper())
    private val nothingCame = Runnable { synchronized(lock) { close() } }

    /** Its notification makes no sound or pop-up: the island shows it, or the first file's pop-up already did. */
    fun quiet(id: String) = card != null || id != first

    private fun title() = "${sum.count} files"
    private fun line() = if (control?.paused == true) "Paused \u00b7 ${(sum.fraction * 100).toInt()}%"
        else "${sum.place} of ${sum.count} \u00b7 ${(sum.fraction * 100).toInt()}%"

    private fun add(id: String, size: Long, after: Int, rest: Long, with: TransferControl) {
        main.removeCallbacks(nothingCame)
        sum.start(id, size, after, rest)
        control = with
        if (id == first) card?.show(title(), "$from \u00b7 ${formatBytes(sum.bytes)}", sum.count.toString(), null, brief = true)
        else card?.rename(title(), sum.count.toString())
    }

    fun progress(id: String, done: Long) {
        synchronized(lock) {
            if (closed || declined) return
            sum.progress(id, done)
            card?.update(line(), sum.fraction, control?.paused == true)
        }
    }
    fun ended(id: String, ok: Boolean) = synchronized(lock) { sum.end(id, ok); next() }
    fun drop(id: String) = synchronized(lock) { sum.drop(id); next() }

    private fun next() {
        main.removeCallbacks(nothingCame)
        if (sum.over) close() else if (!sum.running) main.postDelayed(nothingCame, 8_000)      // the rest was cancelled there, or the PC is gone
    }

    private fun close() {
        if (closed) return
        closed = true
        if (current === this) current = null
        if (declined) return
        if (sum.empty) card?.close()
        else card?.mark(sum.ok, if (sum.ok) "All ${sum.place} files are here" else "Some files didn\u2019t arrive")
    }

    private fun pause() { synchronized(lock) { control }?.let { if (it.paused) it.resume() else it.pause() } }
    private fun declineAll() {
        val now = synchronized(lock) { declined = true; control }
        card?.finish("Declined \u00b7 not saved", 1500)
        now?.cancel()
    }

    companion object {
        private val lock = Any()
        private var current: Together? = null

        /** Null: a file on its own, which gets its own card. */
        fun join(service: IslandService, id: String, size: Long, after: Int, rest: Long, control: TransferControl): Together? = synchronized(lock) {
            val group = current ?: if (after > 0) Together(service, id).also { current = it } else return null
            group.add(id, size, after, rest, control)
            group
        }

        /** "Decline" on the island was meant for all of them. */
        fun refuses(after: Int, rest: Long): Boolean = synchronized(lock) {
            val group = current?.takeIf { it.declined } ?: return false
            group.sum.expect(after, rest)
            group.next()
            true
        }
    }
}
