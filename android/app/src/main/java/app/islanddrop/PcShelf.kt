package app.islanddrop

import android.os.Handler
import android.os.Looper
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.LanMessage
import app.islanddrop.core.LanServer
import app.islanddrop.core.ShelfList
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * The newest pictures on the PC's Phone page (PROTOCOL.md "The newest photos"): small previews go over by themselves, a
 * picture itself only when it is copied or dragged out there. On this Wi-Fi only, never through the relay.
 */
class PcShelf(private val service: IslandService, private val prefs: Prefs, private val tell: (String, Map<String, Any?>) -> Boolean) {
    private val list = ShelfList<Gallery.Photo>({ it.id to it.size })
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "shelf").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var unwatch: (() -> Unit)? = null
    @Volatile private var connected = false
    @Volatile private var newestKnown = -1L         // pictures up to here were there before: they are not "just now"
    private val push = Runnable { runCatching { worker.execute { runCatching { push() } } } }

    init { refresh = { main.post { start() } } }

    private fun on() = prefs.shelf && Gallery.access(service) == Gallery.Access.All

    /** Main thread. Also after the switch or the permission changed. */
    fun start() {
        if (on() && unwatch == null) unwatch = Gallery.watch(service) { soon(500) }
        if (!on()) { unwatch?.invoke(); unwatch = null }
        soon(0)
    }
    private fun soon(ms: Long) { main.removeCallbacks(push); main.postDelayed(push, ms) }

    fun connected() { connected = true; list.forgetLast(); main.post { start() } }
    fun disconnected() { connected = false }
    fun stop() {
        refresh = null
        main.removeCallbacksAndMessages(null)
        unwatch?.invoke()
        unwatch = null
        list.clear()
        worker.shutdown()
    }

    private fun push() {
        if (!on()) {
            list.clear()
            newestKnown = -1L
            if (connected) tell("shelf", mapOf("photos" to emptyList<Any>()))
            return
        }
        val photos = Gallery.newest(service, 12).filter { !it.fromIsland }.take(COUNT)
        val before = newestKnown
        newestKnown = maxOf(before, photos.maxOfOrNull { it.id } ?: 0L)
        if (!connected) return
        val now = list.list(photos) ?: return
        val fresh = now.firstOrNull { (_, p) -> before >= 0 && p.id > before && p.screenshot && System.currentTimeMillis() - p.at in -5_000..20_000 }
        tell("shelf", buildMap {
            put("photos", now.map { (id, p) ->
                val thumb = ShareHandoff.open(service, p.uri)?.let { f -> try { Thumb.of(f) } finally { f.close() } }
                LanMessage(id, false, p.name, p.size, p.mime, p.at, thumb).fields() + ("shot" to p.screenshot)
            })
            fresh?.let { put("fresh", it.first) }
        })
    }

    /** The PC wants one of them. */
    fun outgoing(id: String): LanServer.Outgoing? {
        val photo = list.find(id)?.takeIf { on() } ?: return null
        return object : LanServer.Outgoing {
            override val size = photo.size
            override fun open(from: Long): InputStream? = runCatching {
                service.contentResolver.openInputStream(photo.uri)?.also { s ->
                    var left = from
                    while (left > 0) { val n = s.skip(left); if (n <= 0) { s.close(); return null }; left -= n }
                }
            }.getOrNull()
            override fun progress(sent: Long) = Unit
            override fun gate() = Unit
            override fun finished(saved: Boolean, why: String) = Unit
        }
    }

    companion object {
        private const val COUNT = 5
        /** The switch or the permission changed. Set while the service runs. */
        @Volatile var refresh: (() -> Unit)? = null
    }
}
