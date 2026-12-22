package app.islanddrop.core

/**
 * Files the PC sent together, counted as one: each file says how many still come `after` it and how big they are, so
 * there is one progress for all of them. Not thread safe; its owner locks.
 */
class Arrivals {
    private class One(val size: Long, var done: Long = 0, var ok: Boolean? = null)

    private val files = LinkedHashMap<String, One>()
    private var after = 0
    private var rest = 0L

    val count: Int get() = files.size + after
    /** Which one is arriving: 3 of 5. */
    val place: Int get() = files.size
    val bytes: Long get() = files.values.sumOf { it.size } + rest
    val fraction: Float get() = bytes.let { all -> if (all > 0) (files.values.sumOf { it.done }.toDouble() / all).toFloat().coerceIn(0f, 1f) else 1f }
    val running: Boolean get() = files.values.any { it.ok == null }
    /** Nothing is arriving and nothing more was announced. */
    val over: Boolean get() = !running && after == 0
    val ok: Boolean get() = files.values.all { it.ok == true }
    val empty: Boolean get() = files.isEmpty()

    fun start(id: String, size: Long, after: Int, rest: Long) {
        files.remove(id)                              // the same one again, after the connection broke
        files[id] = One(size)
        expect(after, rest)
    }
    fun expect(after: Int, rest: Long) { this.after = after.coerceAtLeast(0); this.rest = if (after > 0) rest.coerceAtLeast(0) else 0 }
    fun progress(id: String, done: Long) { files[id]?.let { it.done = done.coerceIn(0, it.size) } }
    fun end(id: String, ok: Boolean) { files[id]?.let { it.ok = ok; if (ok) it.done = it.size } }
    /** Declined, or taken back by the PC: as if it had never been one of them. */
    fun drop(id: String) { files.remove(id) }
}

/** Which new pictures are pages of a scan, while the phone's camera app is open for one. */
object ScanPick {
    fun takes(folder: String, owner: String?, camera: String?, screenshot: Boolean, mine: Boolean): Boolean {
        if (screenshot || mine) return false
        if (owner != null && owner == camera) return true
        val f = folder.lowercase()
        return f.startsWith("dcim/") || "scan" in f || "document" in f       // not what a chat app saves meanwhile
    }
}
