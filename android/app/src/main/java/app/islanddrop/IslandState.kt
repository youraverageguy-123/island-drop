package app.islanddrop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * What the screens show, as flows the UI collects: the connection, a counter that moves whenever the history
 * changes, and the transfers in progress. Written by IslandService and the stores (any thread).
 */
object IslandState {
    enum class Phase { Running, Paused, Waiting, Done, Failed, Cancelled }

    data class Transfer(
        val key: String,              // history id: the relay id (received) or "send-…" (sent)
        val batch: String?,           // the share that started it (SendActivity's sheet follows its batch)
        val name: String,
        val mime: String,
        val outgoing: Boolean,
        val total: Long,
        val done: Long = 0,
        val bytesPerSec: Double = 0.0,
        val secondsLeft: Long = -1,
        val phase: Phase = Phase.Running,
        val message: String? = null,  // why it failed
        val index: Int = -1,          // its place in that share (files in order, then the text)
    ) {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
        val finished: Boolean get() = phase == Phase.Done || phase == Phase.Failed || phase == Phase.Cancelled
    }

    private val _status = MutableStateFlow("Not running")
    val status: StateFlow<String> = _status

    enum class Link { None, Wifi, Relay }

    private val _link = MutableStateFlow(Link.None)
    /** How this phone reaches the PC right now. */
    val link: StateFlow<Link> = _link
    fun setLink(l: Link) { _link.value = l }

    private val _history = MutableStateFlow(0L)
    /** Changes whenever the history list does; collect it and re-read Stores.history(). */
    val history: StateFlow<Long> = _history

    private val _transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    val transfers: StateFlow<Map<String, Transfer>> = _transfers

    /** Bumped when pairing or permissions may have changed (the screens re-read them). */
    private val _pairing = MutableStateFlow(0L)
    val pairing: StateFlow<Long> = _pairing

    /** Bumped when the service forgot the PC (it was disconnected over there): the app's screens start over. */
    private val _forgotten = MutableStateFlow(0L)
    val forgotten: StateFlow<Long> = _forgotten

    /** A newer Island, found by the service or by a screen; null while this one is the newest. */
    val update = MutableStateFlow<app.islanddrop.core.Updates.Release?>(null)
    /** The app is on the screen: it says things there, not with a notification. */
    @Volatile var onScreen = false

    fun setStatus(s: String) { _status.value = s }
    fun historyChanged() { _history.update { it + 1 } }
    fun pairingChanged() { _pairing.update { it + 1 } }
    fun pairingForgotten() { _forgotten.update { it + 1 } }

    fun transfer(key: String, change: (Transfer?) -> Transfer?) {
        _transfers.update { all ->
            val next = change(all[key])
            if (next == null) all - key else all + (key to next)
        }
    }

    fun remove(key: String) = transfer(key) { null }

    // How each item of a share ended, kept until its sheet is closed (the sheet may be in the background when a
    // transfer finishes and leaves `transfers`): batch -> index -> final state.
    private val _batches = MutableStateFlow<Map<String, Map<Int, Transfer>>>(emptyMap())
    val batches: StateFlow<Map<String, Map<Int, Transfer>>> = _batches

    fun batchResult(t: Transfer) {
        val batch = t.batch ?: return
        if (t.index < 0) return
        _batches.update { all -> all + (batch to ((all[batch] ?: emptyMap()) + (t.index to t))) }
    }

    fun forgetBatch(batch: String) = _batches.update { it - batch }
}
