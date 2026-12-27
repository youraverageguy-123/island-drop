package app.islanddrop

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.media.browse.MediaBrowser
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.util.Size
import android.widget.Toast
import app.islanddrop.core.InboxItem
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.Lan
import app.islanddrop.core.LanMessage
import app.islanddrop.core.MiniJson
import app.islanddrop.core.Pretty
import app.islanddrop.core.RateMeter
import app.islanddrop.core.Relay
import app.islanddrop.core.RelayError
import app.islanddrop.core.SafeName
import app.islanddrop.core.SignalSeen
import app.islanddrop.core.asMap
import app.islanddrop.core.TakeBack
import app.islanddrop.core.TransferControl
import app.islanddrop.core.TransferError
import app.islanddrop.core.Transfers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Always-on service: answers the PC on the same Wi-Fi (LanLink) and, if a relay is set up too, keeps a small WebSocket
 * open to it (the PC's "new file" pushes arrive on it). Receives files with Pause / Decline, and sends what the user
 * shares. Android requires a foreground notification for this; it lives in the silent "Connection" channel.
 */
class IslandService : Service() {
    companion object {
        const val ACTION_SEND = "app.islanddrop.SEND"
        const val ACTION_PAUSE = "app.islanddrop.PAUSE"
        const val ACTION_RESUME = "app.islanddrop.RESUME"
        const val ACTION_DECLINE = "app.islanddrop.DECLINE"
        const val ACTION_HIDE = "app.islanddrop.HIDE"
        const val ACTION_ACCEPT = "app.islanddrop.ACCEPT"
        const val ACTION_CANCEL_SEND = "app.islanddrop.CANCEL_SEND"
        const val ACTION_TAKE_BACK = "app.islanddrop.TAKE_BACK"
        const val ACTION_COPY = "app.islanddrop.COPY"
        const val ACTION_UNPAIR = "app.islanddrop.UNPAIR"
        const val ACTION_NO_CLICKER = "app.islanddrop.NO_CLICKER"
        const val ACTION_STOP_RING = "app.islanddrop.STOP_RING"
        const val ACTION_ALONG_HIDE = "app.islanddrop.ALONG_HIDE"
        const val ACTION_TIME_UP = "app.islanddrop.TIME_UP"
        const val ACTION_UPDATE_LATER = "app.islanddrop.UPDATE_LATER"
        /** The relay says when something is new. Looking anyway is only for a message that got lost on the way. */
        private const val BEATS_PER_SYNC = 6
        private const val SPOTIFY = "com.spotify.music"
        const val EXTRA_ID = "id"
        const val EXTRA_TEXT = "text"
        const val EXTRA_SHARE = "share"
        const val EXTRA_BATCH = "batch"

        val status: String get() = IslandState.status.value

        /** Pause / resume / decline a receive, or cancel a send, by its history id (from the app's screens). */
        fun control(context: Context, action: String, id: String) {
            runCatching { context.startService(Intent(context, IslandService::class.java).setAction(action).putExtra(EXTRA_ID, id)) }
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, IslandService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Mutex()
    private val queue = Channel<Pair<InboxItem, IslandCrypto.Meta>>(Channel.UNLIMITED)
    private val handled = ConcurrentHashMap.newKeySet<String>()        // ids queued, receiving or done
    private val waitingAccept = ConcurrentHashMap<String, Pair<InboxItem, IslandCrypto.Meta>>()
    internal val receiving = ConcurrentHashMap<String, TransferControl>()
    internal val hidden: MutableSet<String> = ConcurrentHashMap.newKeySet()      // their pop-up was swiped away: progress stays quiet
    internal val sending = ConcurrentHashMap<String, TransferControl>()
    // noncePrefixes queued, waiting for Accept or receiving: a relay listing one message under several ids
    // must not get it saved twice.
    private val activePrefixes = ConcurrentHashMap.newKeySet<String>()
    // Inbox checks are coalesced: a flood of "new" pushes from the relay costs one check at a time.
    private val syncRequests = Channel<Unit>(Channel.CONFLATED)
    private val notifIds = AtomicInteger(100)
    private var socket: WebSocket? = null
    @Volatile private var lastPong = 0L
    @Volatile private var openedAt = 0L
    private var socketJob: Job? = null
    private lateinit var pairs: PairStore
    private lateinit var prefs: Prefs
    private lateinit var saver: FileSaver
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    internal lateinit var shelf: PcShelf
        private set
    private val busy = AtomicInteger(0)
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            socket?.cancel()                      // new network: reconnect at once
            scope.launch { lan?.networksChanged() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notices.setup(this)
        pairs = PairStore(this)
        prefs = Prefs(this)
        saver = FileSaver(this)
        SharedTray.attach(this)
        shelf = PcShelf(this, prefs) { kind, fields -> lan?.tell(kind, fields) == true }
        Clicker.tell = { kind, fields -> if (kind == "laser") lan?.tell(kind, fields) == true else sendSignal(kind, fields) }
        Sign.near = { kind, fields -> lan?.tell(kind, fields) == true }
        Sign.far = { kind, fields -> sendSignal(kind, fields) }
        tools = PcTools(this, main) { kind, fields -> sendSignal(kind, fields) }.also { it.start() }
        Scan.tell = { id, state, pages, name ->
            scope.launch { sendSignal("scan-state", buildMap { put("id", id); put("state", state); put("pages", pages); name?.let { put("name", it) } }) }
        }
        // A send that was still running when the app was killed never finished.
        runCatching {
            val history = Stores.history(this)
            // What was kept while waiting for the PC goes on by itself (LanLink.start).
            val kept = File(filesDir, "outbox").listFiles { f -> f.name.endsWith(".json") }.orEmpty()
                .mapNotNull { f -> runCatching { MiniJson.parse(f.readText()).asMap()["key"] as? String }.getOrNull() }.toSet()
            for (e in history.all()) {
                if (!e.sent || (e.status != "sending" && e.status != "waiting")) continue
                history.update(e.id) { it.copy(status = if (e.id in kept) "waiting" else "failed") }
            }
        }
        startForeground(Notices.ID_CONNECTION, Notices.connection(this, "Looking for your PC"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netCallback)
        // The sticky battery broadcast arrives at once with the current level, then on every change.
        val battery = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(batteryReceiver, battery, RECEIVER_NOT_EXPORTED)
        else registerReceiver(batteryReceiver, battery)
        scope.launch { connect() }
        // One failing receive must not end the queue (runCatching also catches Errors).
        scope.launch { for ((item, meta) in queue) runCatching { receive(item, meta) } }
        scope.launch {
            for (r in syncRequests) {
                runCatching { sync() }
                delay(1_000L)                                  // at most one inbox check a second
            }
        }
        scope.launch {
            var beats = 0
            while (isActive) {
                delay(5 * 60_000L)
                runCatching { tools?.beat() }                                                     // nothing of this uses the network
                if (++beats % BEATS_PER_SYNC == 0) requestSync()
            }
        }
        scope.launch { while (isActive) { delay(60_000L); runCatching { updateCheck() }; delay(59 * 60_000L) } }
    }

    /** A few times a day: says it once per version when GitHub has a newer Island. Nothing is downloaded. */
    private fun updateCheck() {
        if (!prefs.autoUpdate || !prefs.updateCheckDue()) return
        prefs.lastUpdateCheck = System.currentTimeMillis()                                         // also when GitHub can't be reached
        val release = Updater(this).check() ?: return
        if (prefs.notifiedVersion == release.version || prefs.askedVersion == release.version) return
        prefs.notifiedVersion = release.version
        if (!IslandState.onScreen) Notices.nm(this).notify(Notices.ID_UPDATE, Notices.update(this, release))
    }

    private var tools: PcTools? = null
    /** Something besides the battery is new for the PC. */
    internal fun stateChanged() { scope.launch { sendStatus() } }
    /** Away from the main thread, which may not use the network. */
    internal fun off(work: () -> Unit) { scope.launch { work() } }

    private fun requestSync() { syncRequests.trySend(Unit) }

    override fun onDestroy() {
        Scan.tell = null
        tools?.close()
        tools = null
        Along.clear(this)
        Sign.near = null
        Sign.far = null
        shelf.stop()
        SharedTray.detach()
        Clicker.tell = null
        Clicker.ended()
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) }
        runCatching { unregisterReceiver(batteryReceiver) }
        stopRinging()
        lan?.close()
        IslandState.setLink(IslandState.Link.None)
        socket?.cancel()
        scope.cancel()
        setStatus("Not running")
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            null -> scope.launch { connect() }             // started again: perhaps with a new pairing
            ACTION_SEND -> handleShare(intent)
            ACTION_PAUSE -> id?.let { receiving[it]?.pause() }
            ACTION_RESUME -> id?.let { receiving[it]?.resume() }
            ACTION_DECLINE -> id?.let { decline(it) }
            ACTION_HIDE -> id?.let { hidden += it }
            ACTION_ACCEPT -> id?.let { accept(it) }
            ACTION_CANCEL_SEND -> id?.let { if (lan?.cancel(it) != true) sending[it]?.cancel() }
            ACTION_TAKE_BACK -> id?.let { takeBackSent(it) }
            ACTION_NO_CLICKER -> Clicker.notNow(this)
            ACTION_STOP_RING -> stopRinging()
            ACTION_ALONG_HIDE -> id?.let { Along.hide(it) }
            ACTION_TIME_UP -> Along.check()
            ACTION_UPDATE_LATER -> { id?.let { prefs.askedVersion = it }; Notices.nm(this).cancel(Notices.ID_UPDATE) }
            ACTION_COPY -> id?.let { key ->
                Stores.history(this).all().firstOrNull { it.id == key }?.let { Clip.copy(this, it) }
            }
            ACTION_UNPAIR -> scope.launch {
                lan?.unpair()
                lan?.pairing?.takeIf { it.hasRelay }?.relay()?.unpair()
                forgetPairing()
                // The replay list is kept: noncePrefixes are random per message, so old entries never hurt a new
                // pairing, while clearing it would let a relay replay the last 48 h after a re-pair.
                stopSelf()
            }
        }
        return START_STICKY
    }

    @Volatile private var lan: LanLink? = null
    @Volatile private var relayUp = false

    /** Starts (or, after pairing again, replaces) the ways to the PC that this pairing has. */
    @Synchronized
    private fun connect() {
        val pairing = pairs.load()
        if (pairing == null) {
            setStatus("Not paired")
            stopSelf()
            return
        }
        if (lan?.pairing == pairing) return
        lan?.takeIf { it.pairing.pairId != pairing.pairId }?.discard()
        lan?.close()
        socketJob?.cancel()
        socket?.cancel()
        relayUp = false
        live = pairing
        lan = LanLink(this, pairing, scope).also { it.start() }
        linkChanged(null)
        if (pairing.hasRelay) socketJob = scope.launch { socketLoop() }
    }

    private fun forgetPairing() {
        pairs.clear()
        lan?.discard()
        SharedTray.forget(this)
        main.post { Along.clear(this) }
        // Kept for that PC by an earlier run of the app.
        for (card in java.io.File(filesDir, "outbox").listFiles { f -> f.name.endsWith(".json") }.orEmpty()) {
            val key = runCatching { MiniJson.parse(card.readText()).asMap()["key"] as? String }.getOrNull() ?: continue
            Stores.history(this).update(key) { if (it.status == "waiting") it.copy(status = "failed") else it }
        }
        java.io.File(filesDir, "outbox").listFiles().orEmpty().forEach { it.delete() }
        prefs.pcName = null
        IslandState.pairingChanged()
        IslandState.pairingForgotten()
    }

    /** A connection came or went: what the screens and the quiet notification say. pcName: what the PC just told us. */
    internal fun linkChanged(pcName: String?) {
        if (pcName != null && pcName != prefs.pcName) prefs.pcName = pcName
        val link = if (lan?.connected == true) IslandState.Link.Wifi else if (relayUp) IslandState.Link.Relay else IslandState.Link.None
        IslandState.setLink(link)
        tools?.link(near = link == IslandState.Link.Wifi, any = link != IslandState.Link.None)
        val pc = prefs.pcName ?: "your PC"
        setStatus(when (link) {
            IslandState.Link.Wifi -> "Connected to $pc on this Wi-Fi"
            IslandState.Link.Relay -> "Connected to $pc over the internet"
            IslandState.Link.None -> "Looking for $pc"
        })
        IslandState.pairingChanged()
    }

    private fun setStatus(s: String) {
        IslandState.setStatus(s)
        if (s != "Not running") Notices.nm(this).notify(Notices.ID_CONNECTION, Notices.connection(this, s))
    }

    // ── connection ────────────────────────────────────────────────────────────
    private suspend fun socketLoop() {
        var backoff = 1_000L
        while (scope.isActive) {
            val pairing = pairs.load()
            if (pairing == null) {
                setStatus("Not paired")
                stopSelf()
                return
            }
            if (!pairing.hasRelay) return
            val relay = pairing.relay()
            val closed = Channel<String>(1)
            openedAt = 0L
            socket = relay.websocket(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    lastPong = System.currentTimeMillis()
                    openedAt = lastPong
                    relayUp = true
                    linkChanged(null)
                    requestSync()
                    sendStatus()                                   // the PC shows the battery right away
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == "pong") { lastPong = System.currentTimeMillis(); return }
                    if (text.contains("\"signal\"")) { onSignalFrame(text); return }
                    if (text.contains("\"new\"")) requestSync()
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.trySend(if (code == 4001) "unpaired" else "closed") }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closed.trySend(if (response?.code == 401) "unpaired" else "failed")
                }
            })
            // Keepalive: "ping" every 2 min (answered by the relay without waking it); no "pong" = dead link.
            val pinger = scope.launch {
                while (isActive) {
                    delay(120_000L)
                    socket?.send("ping")
                    delay(30_000L)
                    if (System.currentTimeMillis() - lastPong > 150_000L) socket?.cancel()
                }
            }
            val why = closed.receive()
            pinger.cancel()
            relayUp = false
            if (why == "unpaired") {
                setStatus("Unpaired on the PC. Pair again.")
                forgetPairing()
                stopSelf()
                return
            }
            linkChanged(null)
            // Back off unless the connection actually lasted: a relay that accepts and drops the socket at once
            // must not get a reconnect (and an inbox check) every 2 s forever.
            val lasted = openedAt > 0 && System.currentTimeMillis() - openedAt > 60_000L
            backoff = if (lasted) 2_000L else minOf(backoff * 2, 60_000L)
            delay(backoff)
        }
    }

    /** Looks at the inbox: queues new files (or asks first), drops replays. */
    private suspend fun sync() = syncLock.withLock {
        val pairing = pairs.load()?.takeIf { it.hasRelay } ?: return@withLock
        val relay = pairing.relay()
        runCatching { checkDelivered() }                 // only asks the relay while something is unconfirmed
        val items = try { relay.inbox("phone") } catch (e: Exception) { return@withLock }
        val seen = Stores.seen(this)
        for (item in items) {
            if (item.id in handled) continue
            val meta = try {
                IslandCrypto.decryptMeta(pairing.keys.encKey, item.meta, "phone")
            } catch (e: Exception) {
                continue   // not readable with our key (or not for us): leave it
            }
            if (seen.isReplay(meta)) {                  // stale or already saved: the relay is replaying it
                seen.add(meta.noncePrefix, meta.t)
                relay.delete(item.id)
                continue
            }
            if (!activePrefixes.add(meta.noncePrefix)) continue   // the same message under another id
            handled.add(item.id)
            if (prefs.autoAccept || prefs.resumeOf(item.id) != null) queue.trySend(item to meta) else askFirst(item, meta)
        }
    }

    // ── receiving ─────────────────────────────────────────────────────────────
    private fun askFirst(item: InboxItem, meta: IslandCrypto.Meta) {
        waitingAccept[item.id] = item to meta
        askNotification(item.id, if (meta.kind == "text") "Text from your PC" else "Your PC wants to send",
            "${SafeName.of(meta.name)} · ${formatBytes(meta.size)}")
    }

    internal fun askNotification(id: String, title: String, line: String) {
        val n = notifId(id)
        Notices.nm(this).notify(n, Notification.Builder(this, Notices.CH_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle(title)
            .setContentText(line)
            .addAction(Notification.Action.Builder(null, "Accept", Notices.serviceAction(this, ACTION_ACCEPT, id, n * 10 + 1)).build())
            .addAction(Notification.Action.Builder(null, "Decline", Notices.serviceAction(this, ACTION_DECLINE, id, n * 10 + 2)).build())
            .setCategory(Notification.CATEGORY_MESSAGE)
            .build())
    }

    internal fun dropNotification(id: String) = Notices.nm(this).cancel(notifId(id))

    private fun accept(id: String) {
        if (lan?.answer(id, true) == true) return
        val pending = waitingAccept.remove(id) ?: return
        queue.trySend(pending)
    }

    private fun decline(id: String) {
        val running = receiving[id]
        if (running != null) { running.cancel(); return }    // receive() cleans up
        if (lan?.answer(id, false) == true) return
        val pending = waitingAccept.remove(id)
        Notices.nm(this).cancel(notifId(id))
        scope.launch {
            try {
                val pairing = pairs.load() ?: return@launch
                pending?.second?.let { Stores.seen(this@IslandService).add(it.noncePrefix, it.t) }   // before the delete
                pairing.relay().delete(id)
            } finally {
                pending?.second?.let { activePrefixes.remove(it.noncePrefix) }
            }
        }
    }

    private val notifMap = ConcurrentHashMap<String, Int>()
    internal fun notifId(id: String) = notifMap.getOrPut(id) { notifIds.incrementAndGet() }

    private fun receive(item: InboxItem, meta: IslandCrypto.Meta) {
        try {
            receiveOne(item, meta)
        } finally {
            activePrefixes.remove(meta.noncePrefix)
        }
    }

    /** Where an interrupted receive continues: only if the file still holds exactly the parts we wrote. */
    private fun resumePoint(id: String, meta: IslandCrypto.Meta): Pair<Uri, Int>? {
        val (uri, done) = prefs.resumeOf(id) ?: return null
        val parts = IslandCrypto.blockCount(meta.size)
        val len = saver.length(uri)
        val k = if (len > 0 && len % IslandCrypto.CHUNK == 0L) len / IslandCrypto.CHUNK else -1L
        // The record is written after each part, so the file may be one part ahead of it (killed in between),
        // never behind. Anything else (deleted, replaced or changed file): start over, never append to it.
        if (k >= 1 && k < parts && (k == done.toLong() || k == done.toLong() + 1)) return uri to (k.toInt() + 1)
        if (saver.isMediaStore(uri)) saver.discard(uri)    // our own pending item (MediaStore ids aren't reused)
        prefs.clearResume(id)
        return null
    }

    private fun receiveOne(item: InboxItem, meta: IslandCrypto.Meta) {
        val pairing = pairs.load() ?: return
        val relay = pairing.relay()
        val seenNow = Stores.seen(this)
        if (seenNow.isReplay(meta)) {        // saved meanwhile under another id, or went stale while waiting
            seenNow.add(meta.noncePrefix, meta.t)
            relay.delete(item.id)
            return
        }
        val control = TransferControl()
        receiving[item.id] = control
        val name = SafeName.of(meta.name)
        val ui = ReceiveUi(this, item.id, name, meta, notifId(item.id), control)
        control.onChange = { ui.refresh() }
        holdAwake(true)
        val seen = Stores.seen(this)
        var target: FileSaver.Target? = null
        try {
            ui.start()
            if (meta.kind == "text") {
                if (meta.size > 1_048_576) throw TransferError("relay", "Text too long")
                val out = ByteArrayOutputStream()
                Transfers.receive(relay, pairing.keys.encKey, item.id, meta, { out.write(it) }, { d, t -> ui.progress(d, t) },
                    control, deleteWhenDone = false)
                seen.add(meta.noncePrefix, meta.t)               // remembered before the relay forgets it
                relay.delete(item.id)
                val text = String(out.toByteArray(), Charsets.UTF_8)
                val entry = ReceivedHistory.Entry(item.id, name, meta.size, "text/plain", System.currentTimeMillis(), null, null,
                    text.take(ReceivedHistory.TEXT_MAX))
                remember(entry)                                  // first: the notification's Copy finds it by id
                ui.text(entry.copy(text = text))
            } else {
                val resume = resumePoint(item.id, meta)
                val startPart = resume?.second ?: 1
                val uri = resume?.first ?: saver.create(name, meta.mime).also { target = it }.uri
                if (target == null) target = FileSaver.Target(uri, saver.folderLabel(), saver.isMediaStore(uri))
                saver.open(uri, append = resume != null).use { out ->
                    Transfers.receive(relay, pairing.keys.encKey, item.id, meta, { out.write(it) }, { d, t ->
                        prefs.setResume(item.id, uri, d)
                        ui.progress(d, t)
                    }, control, startPart, deleteWhenDone = false)
                }
                saver.finish(uri)
                prefs.clearResume(item.id)
                seen.add(meta.noncePrefix, meta.t)               // remembered before the relay forgets it
                relay.delete(item.id)
                val mime = saver.mimeFor(name, meta.mime)
                val entry = ReceivedHistory.Entry(item.id, saver.displayName(uri) ?: name, meta.size, mime,
                    System.currentTimeMillis(), uri, target!!.label, null)
                remember(entry)                                  // first: Copy (card, notification) finds it by id
                ui.saved(entry, target!!.label)
            }
        } catch (e: TransferError) {
            when (e.code) {
                "declined" -> {
                    target?.let { saver.discard(it.uri) }
                    prefs.clearResume(item.id)
                    seen.add(meta.noncePrefix, meta.t)
                    relay.delete(item.id)
                    ui.declined()
                }
                "network" -> {
                    ui.failed("Connection lost · will resume")
                    handled.remove(item.id)                     // the next sync resumes from the saved part
                }
                else -> {
                    target?.let { saver.discard(it.uri) }
                    prefs.clearResume(item.id)
                    relay.delete(item.id)
                    ui.failed(e.message ?: "Failed")
                }
            }
        } catch (e: Exception) {
            target?.let { saver.discard(it.uri) }
            prefs.clearResume(item.id)
            ui.failed(e.message ?: "Couldn't save it")
        } finally {
            receiving.remove(item.id)
            holdAwake(false)
        }
    }

    internal fun remember(e: ReceivedHistory.Entry) {
        runCatching { Stores.history(this).add(e) }
    }

    // ── sending (share sheet) ─────────────────────────────────────────────────
    private fun handleShare(intent: Intent) {
        // Files arrive already open (see SendActivity: the sharing app's read grant ends with that activity).
        val files = intent.getStringExtra(EXTRA_SHARE)?.let(ShareHandoff::take).orEmpty()
        val text = intent.getStringExtra(EXTRA_TEXT)
        val batch = intent.getStringExtra(EXTRA_BATCH)
        scope.launch {
            val pairing = pairs.load()
            if (pairing == null) { files.forEach { it.close() }; return@launch }
            for ((index, file) in files.withIndex()) {
                // A shared file can be anything another app chose: failing to read it must not crash the service.
                runCatching { sendShared(pairing, file, batch, index) }.onFailure { e ->
                    batch?.let { b -> IslandState.batchResult(IslandState.Transfer("x", b, file.name, file.mime, true, file.size,
                        index = index, phase = IslandState.Phase.Failed, message = if (e is SecurityException) "Island isn't allowed to read it" else (e.message ?: "Can't read it"))) }
                    Notices.nm(this@IslandService).notify(notifIds.incrementAndGet(), Notification.Builder(this@IslandService, Notices.CH_ACTIVITY)
                        .setSmallIcon(R.drawable.ic_stat_island)
                        .setContentTitle("Couldn't send ${file.name}")
                        .setContentText(if (e is SecurityException) "Island isn't allowed to read it" else (e.message ?: "Can't read it"))
                        .setTimeoutAfter(10_000)
                        .build())
                }
            }
            if (!text.isNullOrBlank()) runCatching { sendText(pairing, text, batch, files.size) }
        }
    }

    private fun sendText(pairing: PairStore.Pairing, text: String, batch: String?, index: Int = -1) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val isUrl = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text.trim())
        send(pairing, if (isUrl) "shared-link.txt" else "shared-text.txt", if (isUrl) "text/uri-list" else "text/plain",
            bytes.size.toLong(), text, batch, index, SendSource.Bytes(bytes))
    }

    internal fun tellWifi(kind: String, fields: Map<String, Any?>): Boolean = lan?.tell(kind, fields) == true

    /** The PC wants something that was put on the shared tray here. */
    internal fun sendFromTray(item: app.islanddrop.core.TrayItem) {
        scope.launch {
            val pairing = pairs.load() ?: return@launch
            runCatching {
                val file = ShareHandoff.open(this@IslandService, Uri.parse(item.uri)) ?: throw java.io.IOException("Can't read it any more")
                sendShared(pairing, ShareHandoff.Item(item.name, item.mime, file.size, file.fd), null, -1)
            }.onFailure {
                Notices.nm(this@IslandService).notify(notifIds.incrementAndGet(), Notification.Builder(this@IslandService, Notices.CH_ACTIVITY)
                    .setSmallIcon(R.drawable.ic_stat_island)
                    .setContentTitle("Couldn't send ${item.name}")
                    .setContentText("It was moved or deleted. Take it off the shared tray.")
                    .setTimeoutAfter(10_000)
                    .build())
            }
        }
    }

    private fun sendShared(pairing: PairStore.Pairing, file: ShareHandoff.Item, batch: String?, index: Int) {
        if (file.size >= 0) {
            val thumb = Thumb.of(file)                             // first: it reads from the same file
            send(pairing, file.name, file.mime, file.size, null, batch, index, SendSource.Shared(file), thumb)
            return
        }
        // A stream of unknown length (e.g. a cloud photo): copy it first, the PC wants to know how big it is.
        val temp = File.createTempFile("share", ".bin", cacheDir)
        try {
            file.fd.createInputStream().use { i -> temp.outputStream().use { i.copyTo(it) } }
        } catch (e: Exception) {
            temp.delete()
            throw e
        } finally {
            file.close()
        }
        send(pairing, file.name, file.mime, temp.length(), null, batch, index, SendSource.Kept(temp))
    }

    /** Straight to the PC when it's on this Wi-Fi; through the relay when it isn't and there is one; otherwise it waits. */
    private fun send(pairing: PairStore.Pairing, name: String, mime: String, size: Long, text: String?, batch: String?,
                     index: Int, source: SendSource, thumb: ByteArray? = null) {
        connect()
        val ui = SendUi(this, "send-${System.nanoTime()}", name, mime, size, text, batch, index)
        ui.added()
        val message = LanMessage(Lan.newId(), text != null, name, size, mime, System.currentTimeMillis(), thumb)
        val link = lan
        if (link != null && (link.connected || !pairing.hasRelay)) link.send(message, source, ui)
        else sendThroughRelay(pairing, message, ui, source)
    }

    internal fun sendThroughRelay(pairing: PairStore.Pairing, m: LanMessage, ui: SendUi, source: SendSource) {
        holdAwake(true)
        try {
            ui.sending()
            val input = source.open(0) ?: throw java.io.IOException("Can't read it any more")
            val msgId = input.use {
                Transfers.send(pairing.relay(), pairing.keys.encKey, it, m.size, if (m.isText) "text" else "file", m.name, m.mime,
                    { sent, _, waiting -> ui.progress(sent, waiting) }, ui.control)
            }
            ui.onRelay(msgId)
            // The PC says "received" over the socket; if that was missed, look at its inbox a little later.
            scope.launch { delay(20_000L); checkDelivered() }
            scope.launch { delay(3 * 60_000L); checkDelivered() }
        } catch (e: Exception) {
            if (e is TransferError && e.code == "declined") ui.cancelled()
            else ui.failed(if (e is RelayError && e.status == 401) "This phone is no longer paired" else e.message ?: "no connection")
        } finally {
            runCatching { source.close() }
            holdAwake(false)
        }
    }

    // ── signals: battery to the PC, ring on request (PROTOCOL.md "Signals") ──
    @Volatile private var live: PairStore.Pairing? = null
    private val signalSeen = SignalSeen()
    private var batteryLevel = -1
    private var batteryCharging = false
    private var sentLevel = -1
    private var sentCharging = false
    private var sentAt = 0L

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            onBattery((level * 100 / scale).coerceIn(0, 100), plugged)
        }
    }

    /** Sends on plug / unplug, at 20 / 10 / 100 %, otherwise at most every 2 min while the level moves. */
    @Synchronized
    private fun onBattery(level: Int, charging: Boolean) {
        batteryLevel = level
        batteryCharging = charging
        tools?.battery(level, charging)
        val crossed = (sentLevel > 20 && level <= 20) || (sentLevel > 10 && level <= 10) || (sentLevel in 0..99 && level >= 100)
        val due = level != sentLevel && System.currentTimeMillis() - sentAt >= 120_000L
        if (sentLevel < 0 || charging != sentCharging || crossed || due) sendStatus()
    }

    @Synchronized
    internal fun sendStatus() {
        if (batteryLevel < 0) return
        val tools = tools
        if (sendSignal("status", mapOf("battery" to batteryLevel, "charging" to batteryCharging, "name" to deviceName(),
                "can" to "take-back scan click watch tray sign along " + (tools?.can ?: "")) + (tools?.state() ?: emptyMap()))) {
            sentLevel = batteryLevel
            sentCharging = batteryCharging
            sentAt = System.currentTimeMillis()
        }
    }

    /** "To phone" on a YouTube video: it opens here at the same second, or waits in a notification if the phone is locked. */
    private fun goOnWatching(body: Map<String, Any?>) {
        val id = (body["id"] as? String)?.takeIf { Scan.ID.matches(it) } ?: return
        val address = app.islanddrop.core.Watch.address(body["video"], body["at"]) ?: return
        val open = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = HomeScreen.inUse(this) && android.provider.Settings.canDrawOverlays(this) && runCatching { startActivity(open) }.isSuccess
        if (!opened) {
            Notices.nm(this).notify(Notices.ID_WATCH, Notification.Builder(this, Notices.CH_INCOMING)
                .setSmallIcon(R.drawable.ic_stat_island)
                .setContentTitle("Go on with your video")
                .setContentText("From the same second as on your PC")
                .setContentIntent(PendingIntent.getActivity(this, 14, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build())
        }
        scope.launch { sendSignal("watching", mapOf("id" to id, "state" to if (opened) "open" else "tap")) }
    }

    /** A slideshow began or ended on the PC, or it can't take clicks because another window is in front there. */
    private fun presenting(body: Map<String, Any?>) {
        if (body["on"] != true) {
            Clicker.ended()
            Clicker.notNow(this)
        } else if (body["behind"] == true) {
            Clicker.behind()
        } else {
            if (!Clicker.began((body["seconds"] as? Double)?.takeIf { it >= 0 && it < 86_400 }?.toInt() ?: 0)) return
            Clicker.ask(this)
            scope.launch { sendSignal("clicker", mapOf("state" to "tap")) }
        }
    }

    /** "Scan" on the PC: straight to the camera if the phone is in use, else a notification that opens it. */
    private fun openCamera(id: String) {
        val open = Scan.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = HomeScreen.inUse(this) && android.provider.Settings.canDrawOverlays(this) && runCatching { startActivity(open) }.isSuccess
        if (!opened) {
            Notices.nm(this).notify(Notices.ID_SCAN, Notification.Builder(this, Notices.CH_INCOMING)
                .setSmallIcon(R.drawable.ic_stat_island)
                .setContentTitle("Your PC wants a scan")
                .setContentText("Tap to open the camera")
                .setContentIntent(PendingIntent.getActivity(this, 12, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .setTimeoutAfter(120_000L)
                .build())
        }
        Scan.tell?.invoke(id, if (opened) "open" else "tap", 0, null)
    }

    /** The PC takes back a file it sent a moment ago: gone, unless it was opened or copied here already. */
    private fun giveBack(id: String) {
        val (answer, ui) = Stores.takeBack.ask(id, receiving.containsKey(id))
        if (answer == TakeBack.Answer.Taken) {
            if (ui != null) scope.launch { ui.takenBack() } else receiving[id]?.cancel()
        }
        sendSignal("took-back", mapOf("id" to id.take(64), "how" to answer.word))
    }

    /** "Take back" on something sent: the PC lets go of it, unless it was used there already. */
    private fun takeBackSent(key: String) {
        val say = { text: String -> main.post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() } }
        val id = Stores.sentBack.ask(key)
        if (id == null) { say("It's too late to take this back"); return }
        scope.launch {
            if (!sendSignal("take-back", mapOf("id" to id))) {
                if (Stores.sentBack.silent(id)) say("Your PC isn't here right now")
                return@launch
            }
            delay(6_000L)
            if (Stores.sentBack.silent(id)) say("Your PC didn't answer")
        }
    }

    private fun tookBack(id: String, how: String?) {
        val key = Stores.sentBack.answered(id) ?: return
        if (how == "taken") Stores.history(this).update(key) { it.copy(status = "taken") }
        val text = when (how) {
            "taken" -> "Taken back from your PC"
            "used" -> "It was already used on your PC, so it stays there"
            else -> "Your PC can't take this one back any more"
        }
        main.post { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    }

    internal fun deviceName(): String =
        runCatching { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.DEVICE_NAME) }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: Build.MODEL

    /** Over a live connection only: a signal for a PC that isn't connected is simply lost. */
    private fun sendSignal(kind: String, fields: Map<String, Any?> = emptyMap()): Boolean {
        if (lan?.tell(kind, fields) == true) return true
        val pairing = live ?: return false
        val ws = socket ?: return false
        if (openedAt == 0L) return false
        val data = runCatching { IslandCrypto.encryptSignal(pairing.keys.encKey, kind, fields, "pc") }.getOrNull() ?: return false
        return ws.send(MiniJson.write(mapOf("type" to "signal", "to" to "pc", "data" to data)))
    }

    private fun onSignalFrame(text: String) {
        val pairing = live ?: return
        val data = runCatching { MiniJson.parse(text).asMap()["data"] as? String }.getOrNull() ?: return
        val s = runCatching { IslandCrypto.decryptSignal(pairing.keys.encKey, data, "phone") }.getOrNull() ?: return
        if (!signalSeen.add(s.n)) return                          // the relay replaying a signal
        onSignal(s.kind, s.body, s.t)
    }

    /** t: the PC's clock when it was sent, or null when it came over the Wi-Fi connection (nobody can replay those). */
    internal fun onSignal(kind: String, body: Map<String, Any?>, t: Long?) {
        when (kind) {
            "received" -> (body["id"] as? String)?.let { markDelivered(setOf(it)) }
            "status-request" -> { tools?.wanted(body); sendStatus() }
            "take-back" -> (body["id"] as? String)?.let { giveBack(it) }
            "returnable" -> (body["id"] as? String)?.takeIf { it.length <= 64 }?.let { Stores.sentBack.offered(it, body["seconds"] as? Double ?: 0.0) }
            "took-back" -> (body["id"] as? String)?.let { tookBack(it, body["how"] as? String) }
            "scan" -> (body["id"] as? String)?.takeIf { Scan.ID.matches(it) }?.let { main.post { openCamera(it) } }
            "scan-stop" -> (body["id"] as? String)?.takeIf { Scan.ID.matches(it) }?.let { main.post { Scan.stopFromPc(this, it) } }
            "sign" -> (body["id"] as? String)?.takeIf { Scan.ID.matches(it) }?.let { main.post { Sign.ask(this, it) } }
            "sign-stop" -> (body["id"] as? String)?.let { main.post { Sign.stopFromPc(this, it) } }
            "sign-again" -> (body["id"] as? String)?.let { Sign.again(it) }
            "along" -> Along.heard(this, body)
            "number", "ticket", "note", "buds", "buds-go" -> tools?.onSignal(kind, body)
            "present" -> main.post { presenting(body) }
            "watch" -> main.post { goOnWatching(body) }
            "tray", "tray-get", "tray-drop" -> if (t == null) SharedTray.onSignal(kind, body)   // on this Wi-Fi only
            "ring" -> startRinging()
            "ring-stop" -> stopRinging()
            "open-spotify" -> main.post { wakeSpotify() }
            "open-spotify-app" -> main.post { openSpotify() }
            "clipboard" -> (body["text"] as? String)?.let { syncedClipboard(it, t) }
            "unpair" -> if (t == null) {
                setStatus("Unpaired on the PC. Pair again.")
                forgetPairing()
                stopSelf()
            }
        }
    }

    private var spotifyBrowser: MediaBrowser? = null
    private val main = Handler(Looper.getMainLooper())  // MediaBrowser and activity starts want the main thread

    /**
     * Continue on phone, first try: start Spotify in the background, without opening it, by connecting to its media
     * browser service (what Android Auto and watches do). Once it runs, Spotify Connect lists this phone and the PC
     * can move the music here. If that isn't enough, the PC follows up with "open-spotify-app".
     */
    private fun wakeSpotify() {
        val svc = runCatching {
            packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService").setPackage(SPOTIFY), 0)
                .firstOrNull()?.serviceInfo
        }.getOrNull() ?: return openSpotify()
        runCatching { spotifyBrowser?.disconnect() }
        val browser = MediaBrowser(this, ComponentName(svc.packageName, svc.name), object : MediaBrowser.ConnectionCallback() {
            override fun onConnectionFailed() = openSpotify()
        }, null)
        spotifyBrowser = browser
        if (runCatching { browser.connect() }.isFailure) openSpotify()
        // Spotify keeps running on its own once started; let go of it after a while.
        main.postDelayed({
            if (spotifyBrowser === browser) {
                runCatching { browser.disconnect() }
                spotifyBrowser = null
            }
        }, 60_000L)
    }

    /**
     * Continue on phone: the PC is moving Spotify here, and Spotify lists this phone only while its app runs.
     * With "Display over other apps" allowed, Android lets the service start it; otherwise a notification asks for a tap.
     */
    private fun openSpotify() {
        val launch = packageManager.getLaunchIntentForPackage(SPOTIFY) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val started = android.provider.Settings.canDrawOverlays(this) && runCatching { startActivity(launch) }.isSuccess
        if (started) return
        Notices.nm(this).notify(Notices.ID_SPOTIFY, Notification.Builder(this, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("Your PC wants to move music here")
            .setContentText("Tap to open Spotify")
            .setContentIntent(PendingIntent.getActivity(this, 11, launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .build())
    }

    private var lastClipboardWrite = 0L

    /**
     * The PC's automatic clipboard sync: straight onto the clipboard. Only text newer than the last one applied
     * (a relay holding back or replaying a signal can't put old text back), at most one write every 2 s. Android 13+
     * shows its own "copied" preview; before that a quiet notification is the only sign it happened.
     */
    private fun syncedClipboard(text: String, t: Long?) {
        if (!prefs.clipboardSync || text.isEmpty() || text.length > 4000) return
        if (t != null && t <= prefs.lastClipboardT) return
        val now = System.currentTimeMillis()
        if (now - lastClipboardWrite in 0 until 2_000L) return
        lastClipboardWrite = now
        if (t != null) prefs.lastClipboardT = t
        runCatching {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From your PC", text))
        }.onSuccess {
            if (Build.VERSION.SDK_INT < 33) {
                Notices.nm(this).notify(Notices.ID_CLIPBOARD, Notification.Builder(this, Notices.CH_ACTIVITY)
                    .setSmallIcon(R.drawable.ic_stat_island)
                    .setContentTitle("Copied from your PC")
                    .setContentText(text.take(80))
                    .setTimeoutAfter(10_000)
                    .setAutoCancel(true)
                    .build())
            }
        }
    }

    // ── delivery of what this phone sent ──────────────────────────────────────
    private fun markDelivered(msgIds: Set<String>) {
        val history = Stores.history(this)
        var changed = false
        for (e in history.all()) {
            if (e.sent && e.status == "sent" && e.msgId in msgIds) {
                history.update(e.id) { it.copy(status = "delivered") }
                changed = true
            }
        }
    }

    /**
     * Fallback for a missed "received" signal: a sent item that is no longer in the PC's inbox was picked up
     * (the PC deletes it once saved). After ~a day the relay drops unclaimed items itself, so those say expired.
     */
    private fun checkDelivered() {
        val pending = Stores.history(this).all().filter { it.sent && it.status == "sent" && it.msgId != null }
        if (pending.isEmpty()) return
        val pairing = pairs.load()?.takeIf { it.hasRelay } ?: return
        val waiting = try { pairing.relay().inbox("pc").map { it.id }.toSet() } catch (e: Exception) { return }
        val now = System.currentTimeMillis()
        val history = Stores.history(this)
        for (e in pending) {
            if (e.msgId in waiting) continue
            history.update(e.id) { it.copy(status = if (now - e.at > 23L * 3600_000L) "expired" else "delivered") }
        }
    }

    // ── Ring my phone ─────────────────────────────────────────────────────────
    private var ringing = false
    private var ringtone: Ringtone? = null
    private var ringStop: Job? = null
    private var savedAlarmVolume = -1

    private fun vibrator(): Vibrator =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else getSystemService(Vibrator::class.java)

    /** Alarm sound at full alarm volume (so it rings on silent too) plus vibration, for up to a minute. */
    @Synchronized
    private fun startRinging() {
        if (!ringing) {
            ringing = true
            val am = getSystemService(AudioManager::class.java)
            savedAlarmVolume = runCatching { am.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrDefault(-1)
            runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
            val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            ringtone = runCatching {
                val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                RingtoneManager.getRingtone(this, uri)?.apply {
                    audioAttributes = alarm
                    isLooping = true
                    play()
                }
            }.getOrNull()
            runCatching {
                val pattern = VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0)
                if (Build.VERSION.SDK_INT >= 33) {
                    vibrator().vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
                } else {
                    @Suppress("DEPRECATION") vibrator().vibrate(pattern, alarm)
                }
            }
            val stop = Notices.serviceAction(this, ACTION_STOP_RING, "ring", 7)
            Notices.nm(this).notify(Notices.ID_RING, Notification.Builder(this, Notices.CH_RING)
                .setSmallIcon(R.drawable.ic_stat_island)
                .setContentTitle("Your PC is ringing this phone")
                .setContentText("Tap to stop")
                .setContentIntent(stop)
                .setDeleteIntent(stop)
                .addAction(Notification.Action.Builder(null, "Stop", stop).build())
                .setCategory(Notification.CATEGORY_ALARM)
                .setOngoing(true)
                .build())
        }
        sendSignal("ring-state", mapOf("ringing" to true))
        ringStop?.cancel()
        ringStop = scope.launch { delay(60_000L); stopRinging() }
    }

    @Synchronized
    private fun stopRinging() {
        ringStop?.cancel()
        ringStop = null
        if (!ringing) return
        ringing = false
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator().cancel() }
        if (savedAlarmVolume >= 0) {
            runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0) }
        }
        savedAlarmVolume = -1
        Notices.nm(this).cancel(Notices.ID_RING)
        sendSignal("ring-state", mapOf("ringing" to false))
    }

    // ── keep the CPU and Wi-Fi up while something is moving ───────────────────
    @Synchronized
    internal fun holdAwake(on: Boolean) {
        if (on) {
            if (busy.getAndIncrement() == 0) {
                wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Island:transfer")
                    .apply { acquire(6 * 3600_000L) }
                @Suppress("DEPRECATION")
                wifiLock = getSystemService(WifiManager::class.java)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Island:transfer").apply { acquire() }
            }
        } else if (busy.decrementAndGet() == 0) {
            runCatching { wakeLock?.release() }
            runCatching { wifiLock?.release() }
            wakeLock = null
            wifiLock = null
        }
    }
}

fun formatBytes(n: Long): String {
    if (n < 1024) return "$n B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = n / 1024.0
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return if (v < 10) "%.1f %s".format(v, units[i]) else "%.0f %s".format(v, units[i])
}

/**
 * How one incoming file is shown: the phone's own island, over whatever is open; with the phone on its side, or
 * without that permission, Android's live chip where the phone has it, otherwise a heads-up notification. All of them offer Pause
 * and Decline; doing nothing accepts. Progress, speed and time left also
 * go to IslandState for the app's Home screen. Once saved: Copy / Open / Share.
 */
private val SAFE_LINK = Regex("^https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+$", RegexOption.IGNORE_CASE)

class ReceiveUi(
    private val service: IslandService,
    private val id: String,
    private val name: String,
    private val meta: IslandCrypto.Meta,
    private val notifId: Int,
    private val control: TransferControl,
    private val thumb: android.graphics.Bitmap? = null,      // came ahead of the file, to show while it arrives
    private val group: Together? = null,                     // one of several: they share one island
) {
    private val nm = Notices.nm(service)
    private val sizeText = formatBytes(meta.size)
    private val useCard = group == null && Prefs(service).popupOnHome && HomeScreen.showCardNow(service)
    private val card = if (useCard) PhoneIsland(service, { if (control.paused) control.resume() else control.pause() }, { control.cancel() }) else null
    private val main = Handler(Looper.getMainLooper())
    private val rate = RateMeter()
    private var fraction = 0f
    private var bytes = 0L
    private var lastPost = 0L
    private val title = if (meta.kind == "text") "Text from your PC" else "From your PC"
    private val from = "From ${Prefs(service).pcName ?: "your PC"}"
    // With an app open: the live chip, quietly. Locked or dark, the pop-up as before.
    private var chip = card == null && group == null && LiveChip.possible(service) && HomeScreen.inUse(service)
    private var over = false

    init {
        IslandState.transfer(id) { IslandState.Transfer(id, null, name, meta.mime, outgoing = false, total = meta.size) }
    }

    fun start() {
        card?.show(name, from, if (meta.kind == "text") "TEXT" else name.substringAfterLast('.', "").ifEmpty { "FILE" }.uppercase().take(4), thumb)
        post(alert = card == null && group?.quiet(id) != true)
        if (chip && LiveChip.known == null) main.postDelayed({
            if (over || LiveChip.works(service, notifId) != false) return@postDelayed
            chip = false                                  // this phone has no chip: the pop-up after all
            nm.cancel(notifId)
            post(alert = true)
        }, 300)
    }

    /** In parts of the relay's size. */
    fun progress(done: Int, total: Int) =
        progressBytes(if (done >= total) meta.size else minOf(meta.size, done.toLong() * IslandCrypto.CHUNK))

    fun progressBytes(done: Long) {
        fraction = if (meta.size > 0) done.toFloat() / meta.size else 1f
        bytes = done
        val now = System.currentTimeMillis()
        rate.add(now, bytes)
        if (now - lastPost > 400 || done == meta.size) { lastPost = now; refresh() }
    }

    private fun line(): String =
        if (control.paused) "$sizeText · paused"
        else listOf("${(fraction * 100).toInt()}% of $sizeText", Pretty.progressLine(rate.bytesPerSec, rate.secondsLeft(bytes, meta.size)))
            .filter { it.isNotEmpty() }.joinToString(" · ")

    fun refresh() {
        IslandState.transfer(id) {
            it?.copy(done = bytes, bytesPerSec = rate.bytesPerSec, secondsLeft = rate.secondsLeft(bytes, meta.size),
                phase = if (control.paused) IslandState.Phase.Paused else IslandState.Phase.Running)
        }
        card?.update("${if (control.paused) "Paused" else from} · ${(fraction * 100).toInt()}%", fraction, control.paused)
        group?.progress(id, bytes)
        post(alert = false)
    }

    private fun post(alert: Boolean) {
        if (id in service.hidden) return
        // With the card on screen the notification stays quiet (it only carries the same controls).
        val b = Notification.Builder(service, if (card != null || chip || group?.quiet(id) == true) Notices.CH_ACTIVITY else Notices.CH_INCOMING)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("$title · $name")
            .setContentText(line())
            .setContentIntent(Notices.openApp(service))
            .setProgress(1000, (fraction * 1000).toInt(), false)
            .setOngoing(chip)                                     // a chip has to be; the pop-up can be swiped away
            .setDeleteIntent(Notices.serviceAction(service, IslandService.ACTION_HIDE, id, notifId * 10 + 6))
            .setOnlyAlertOnce(!alert)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .addAction(Notification.Action.Builder(null, if (control.paused) "Resume" else "Pause",
                Notices.serviceAction(service, if (control.paused) IslandService.ACTION_RESUME else IslandService.ACTION_PAUSE, id, notifId * 10 + 1)).build())
            .addAction(Notification.Action.Builder(null, "Decline",
                Notices.serviceAction(service, IslandService.ACTION_DECLINE, id, notifId * 10 + 2)).build())
        if (thumb != null) b.setLargeIcon(thumb)
        if (chip) LiveChip.ask(b, if (control.paused) "Paused" else "${(fraction * 100).toInt()}%")
        nm.notify(notifId, b.build())
    }

    /** The last word in the notification. After a chip it waits a moment, while the chip says Done. */
    private fun last(n: Notification) {
        if (!chip || LiveChip.known != true) { nm.notify(notifId, n); return }
        nm.notify(notifId, LiveChip.ask(Notification.Builder(service, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("$title · $name")
            .setContentText(sizeText)
            .setContentIntent(Notices.openApp(service))
            .setOngoing(true)
            .setTimeoutAfter(10_000), "Done").setColor(0xFF30D158.toInt()).build())
        main.postDelayed({ nm.notify(notifId, n) }, 1_400)
    }

    private fun finished(phase: IslandState.Phase, message: String? = null) {
        over = true
        service.hidden -= id
        IslandState.transfer(id) { it?.copy(phase = phase, done = if (phase == IslandState.Phase.Done) meta.size else it.done, message = message) }
        main.postDelayed({ IslandState.remove(id) }, 5_000)
        if (phase == IslandState.Phase.Cancelled) group?.drop(id) else group?.ended(id, phase == IslandState.Phase.Done)
    }

    /** A saved file. Images go onto the clipboard straight away when that setting is on. */
    fun saved(entry: ReceivedHistory.Entry, where: String) {
        saved = entry
        if (Stores.takeBack.saved(id, this)) { takenBack(); return }
        finished(IslandState.Phase.Done)
        val uri = entry.uri ?: return
        val visual = entry.mime.startsWith("image/") || entry.mime.startsWith("video/")
        val copied = entry.mime.startsWith("image/") && Prefs(service).autoCopyImages && Clip.copy(service, entry, toast = false)
        val preview = if (visual) runCatching { service.contentResolver.loadThumbnail(uri, Size(720, 720), null) }.getOrNull() else null
        card?.thumbnail(preview)
        card?.offer(if (copied) "Copied · paste anywhere" else "$sizeText · saved to $where", listOf(
            "Open" to { runCatching { service.startActivity(OpenActivity.intent(service, uri, entry.mime, entry.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            "Share" to { runCatching { service.startActivity(Clip.shareIntent(service, entry).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            (if (copied) "Copied" else "Copy") to { Clip.copy(service, entry) },
        ), 7000)
        val open = PendingIntent.getActivity(service, notifId, OpenActivity.intent(service, uri, entry.mime, entry.name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(service, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle(if (copied) "Copied $name" else "Saved $name")
            .setContentText(if (copied) "Ready to paste · saved to $where" else "to $where · $sizeText")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .addAction(Notification.Action.Builder(null, "Copy", Notices.serviceAction(service, IslandService.ACTION_COPY, id, notifId * 10 + 3)).build())
            .addAction(Notification.Action.Builder(null, "Open", open).build())
            .addAction(Notification.Action.Builder(null, "Share", Notices.share(service, entry, notifId * 10 + 5)).build())
        if (preview != null) {
            b.setLargeIcon(preview).setStyle(Notification.BigPictureStyle().bigPicture(preview).bigLargeIcon(null as android.graphics.drawable.Icon?))
        }
        last(b.build())
    }

    fun text(entry: ReceivedHistory.Entry) {
        finished(IslandState.Phase.Done)
        val text = entry.text ?: return
        // On the clipboard right away, ready to paste (writing it is allowed from the background).
        val copied = runCatching {
            service.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From your PC", text))
        }.isSuccess
        val isUrl = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text.trim())
        // Dropped on the PC's island to be opened here: right away or not at all, and only with the phone in use.
        val asked = meta.mime == Clip.OPEN_LINK && abs(System.currentTimeMillis() - meta.t) < 120_000 && HomeScreen.inUse(service)
        if (isUrl && (asked || Prefs(service).openLinks) && openLink(text.trim())) {
            card?.finish("Opened link from your PC", 3000)
            nm.cancel(notifId)
            return
        }
        card?.finish(if (copied) "Copied · ready to paste" else "Received", 6000)
        val b = Notification.Builder(service, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle(if (copied) "Text from your PC · copied" else "Text from your PC")
            .setContentText(text.take(200))
            .setStyle(Notification.BigTextStyle().bigText(text.take(2000)))
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Copy", Notices.serviceAction(service, IslandService.ACTION_COPY, id, notifId * 10 + 3)).build())
        if (isUrl) {
            val view = PendingIntent.getActivity(service, notifId * 10 + 4,
                Intent(Intent.ACTION_VIEW, Uri.parse(text.trim())).addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "Open link", view).build())
        }
        last(b.build())
    }

    /**
     * "Open links from my PC": only web links of the URL alphabet with a host, to a browser (CATEGORY_BROWSABLE).
     * Android allows this from the background only with "Display over other apps"; otherwise the notification
     * with its Open button stays.
     */
    private fun openLink(url: String): Boolean {
        if (url.length > 2048 || !SAFE_LINK.matches(url)) return false
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrEmpty()) return false
        if (!android.provider.Settings.canDrawOverlays(service)) return false
        return runCatching {
            service.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    private var saved: ReceivedHistory.Entry? = null

    /** The PC took it back: the file, its place in the list and its notification go. */
    fun takenBack() {
        main.removeCallbacksAndMessages(null)                   // a "Saved" still waiting behind the chip
        finished(IslandState.Phase.Cancelled)
        saved?.let { e ->
            e.uri?.let { FileSaver(service).discard(it) }
            Stores.history(service).remove(e.id)
        }
        nm.cancel(notifId)
        val said = "The PC took a file back"
        val toast = { if (HomeScreen.inUse(service)) android.widget.Toast.makeText(service, said, android.widget.Toast.LENGTH_SHORT).show() }
        if (card != null) card.replace(said, 2000, toast) else main.post(toast)
    }

    fun declined() {
        if (Stores.takeBack.gone(id)) return takenBack()
        finished(IslandState.Phase.Cancelled)
        card?.finish("Declined · not saved", 1500)
        nm.cancel(notifId)
    }

    fun failed(message: String) {
        finished(IslandState.Phase.Failed, message)
        card?.finish(message, 4000)
        nm.notify(notifId, Notification.Builder(service, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("Couldn't receive $name")
            .setContentText(message)
            .setAutoCancel(true)
            .setTimeoutAfter(30_000)
            .build())
    }
}
