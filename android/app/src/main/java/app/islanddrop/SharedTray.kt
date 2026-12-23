package app.islanddrop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.islanddrop.core.Lan
import app.islanddrop.core.LanMessage
import app.islanddrop.core.TrayItem
import app.islanddrop.core.TrayList
import app.islanddrop.core.TrayRow
import app.islanddrop.core.UndoOffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * One tray on both devices (PROTOCOL.md "The shared tray"). Each side tells the other what is on it, with small pictures;
 * a file moves only when someone asks for it, and then like any other file. On this Wi-Fi only.
 */
object SharedTray {
    /**
     * pc: null while the PC doesn't share its tray. asked: on its way here. got: PC id -> the history entry of its copy
     * here. away: taken off, but Undo can still bring it back.
     */
    data class Now(val pc: List<TrayItem>? = null, val mine: List<TrayItem> = emptyList(), val asked: Set<String> = emptySet(),
                   val got: Map<String, String> = emptyMap(), val away: Set<String> = emptySet()) {
        fun isAway(row: TrayRow) = row.ids.any { it in away }
    }

    private val _now = MutableStateFlow(Now())
    val now: StateFlow<Now> = _now
    val thumbs = ConcurrentHashMap<String, ByteArray>()

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "tray").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var service: IslandService? = null
    @Volatile private var loaded = false

    fun attach(s: IslandService) { service = s; load(s) }
    fun detach() { service = null; disconnected() }

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val mine = TrayList.readMine(prefs(context).getString("mine", null))
        _now.update { it.copy(mine = mine) }
    }
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("tray", Context.MODE_PRIVATE)
    private fun keep(context: Context, change: (List<TrayItem>) -> List<TrayItem>) {
        load(context)
        val before = _now.value.mine
        _now.update { it.copy(mine = change(it.mine)) }
        val after = _now.value.mine
        prefs(context).edit().putString("mine", TrayList.write(after)).apply()
        for (gone in before.filter { b -> after.none { it.uri == b.uri } }) {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(gone.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        push()
    }

    /** Picked with "Add". How many couldn't be put on it. Not on the main thread. */
    fun add(context: Context, uris: List<Uri>): Int {
        var bad = 0
        val items = uris.mapNotNull { uri ->
            val item = runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ShareHandoff.open(context, uri)?.let { f -> f.close(); if (f.size < 0) null else TrayItem(Lan.newId(), f.name, f.size, f.mime, uri.toString()) }
            }.getOrNull()
            if (item == null) bad++
            item
        }
        if (items.isNotEmpty()) keep(context) { was -> (was.filter { w -> items.none { it.uri == w.uri } } + items).takeLast(TrayList.MAX) }
        return bad
    }

    /** What was just taken off. The PC is told only once the time is up, so Undo has nothing to fetch back. */
    val undo = UndoOffer<TrayRow>(SystemClock::uptimeMillis, { ms, then -> main.postDelayed(then, ms) }, ::off)
    @Volatile private var home: Context? = null

    /** Off the tray, here and there, unless undone in time. The files themselves stay. */
    fun takeOff(context: Context, rows: List<TrayRow>, lasts: Long) {
        home = context.applicationContext
        val new = rows.filter { !_now.value.isAway(it) }
        _now.update { it.copy(away = it.away + new.flatMap { r -> r.ids }) }
        undo.took(new, lasts)
    }
    fun putBack(): List<TrayRow> = undo.back().also { rows -> _now.update { it.copy(away = it.away - rows.flatMap { r -> r.ids }.toSet()) } }

    private fun off(rows: List<TrayRow>) {
        val ids = rows.flatMap { it.ids }.toSet()
        for (r in rows) r.pc?.let { tell("tray-drop", it.id) }
        if (rows.any { it.mine != null }) home?.let { c -> keep(c) { was -> was.filter { it.id !in ids } } }
        _now.update { it.copy(pc = it.pc?.filter { p -> p.id !in ids }, away = it.away - ids) }
    }

    /** "Tap what you want here." */
    fun want(id: String) {
        if (_now.value.pc?.any { it.id == id } != true) return
        _now.update { it.copy(asked = it.asked + id) }
        main.postDelayed({ if (id !in _now.value.got) _now.update { it.copy(asked = it.asked - id) } }, 15_000)
        tell("tray-get", id)
    }
    private fun tell(kind: String, id: String) { worker.execute { runCatching { service?.tellWifi(kind, mapOf("id" to id)) } } }

    /** The PC sends something that was asked for here: no need to ask again whether it may. */
    fun expected(m: LanMessage): Boolean = asked(m) != null
    private fun asked(m: LanMessage): TrayItem? {
        val now = _now.value
        return now.pc?.firstOrNull { it.id in now.asked && it.id !in now.got && !m.isText && it.size == m.size && it.name == app.islanddrop.core.SafeName.of(m.name) }
    }
    fun came(m: LanMessage, entry: String) {
        val item = asked(m) ?: return
        _now.update { it.copy(got = it.got + (item.id to entry), asked = it.asked - item.id) }
    }

    fun onSignal(kind: String, body: Map<String, Any?>) {
        val s = service ?: return
        when (kind) {
            "tray" -> {
                val list = TrayList.read(body)
                val first = _now.value.pc == null
                thumbs.keys.retainAll(list.orEmpty().map { it.first.id }.toSet())
                list?.forEach { (item, thumb) -> if (thumb != null) thumbs[item.id] = thumb }
                _now.update { n -> n.copy(pc = list?.map { it.first }, got = n.got.filterKeys { id -> list?.any { it.first.id == id } == true }) }
                if (list != null && first) push()          // it shares its tray: now it may know what is on ours
            }
            // Only what was put on the tray here, by the id we gave it.
            "tray-get" -> mine(body)?.let { s.sendFromTray(it) }
            "tray-drop" -> mine(body)?.let { m -> keep(s) { was -> was.filter { it.id != m.id } } }
        }
    }
    private fun mine(body: Map<String, Any?>): TrayItem? = _now.value.mine.firstOrNull { it.id == body["id"] && _now.value.pc != null }

    fun disconnected() { thumbs.clear(); _now.update { it.copy(pc = null, asked = emptySet(), got = emptyMap()) } }

    /** Another PC, or none: what was meant for this one isn't shown to the next. */
    fun forget(context: Context) { undo.forget(); disconnected(); keep(context) { emptyList() }; _now.update { it.copy(away = emptySet()) } }

    private fun push() {
        worker.execute {
            val s = service ?: return@execute
            if (_now.value.pc == null) return@execute
            var room = 500 * 1024                          // one message holds a megabyte
            val items = _now.value.mine.map { m ->
                val thumb = if (room < Lan.MAX_THUMB) null else runCatching {
                    ShareHandoff.open(s, Uri.parse(m.uri))?.let { f -> try { Thumb.of(f) } finally { f.close() } }
                }.getOrNull()
                room -= thumb?.size ?: 0
                m.fields(thumb)
            }
            runCatching { s.tellWifi("tray", mapOf("items" to items)) }
        }
    }
}
