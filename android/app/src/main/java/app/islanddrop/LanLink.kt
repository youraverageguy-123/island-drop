package app.islanddrop

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.StatFs
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.LanMessage
import app.islanddrop.core.LanServer
import app.islanddrop.core.MiniJson
import app.islanddrop.core.SafeName
import app.islanddrop.core.TransferControl
import app.islanddrop.core.TransferError
import app.islanddrop.core.asMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Bytes to send that can be read again from any point. Closed once the send is over. */
interface SendSource : Closeable {
    fun open(from: Long): InputStream?

    class Shared(private val item: ShareHandoff.Item) : SendSource {
        override fun open(from: Long): InputStream? {
            // A stream over the descriptor that doesn't own it: closing it leaves the file open for another try.
            val input = FileInputStream(item.fd.fileDescriptor)
            val moved = runCatching { input.channel.position(item.fd.startOffset + from) }.isSuccess
            return if (moved || from == 0L) input else null
        }
        override fun close() = item.close()
    }

    class Kept(private val file: File) : SendSource {
        override fun open(from: Long): InputStream? =
            runCatching { file.inputStream().apply { channel.position(from) } }.getOrNull()
        override fun close() { file.delete() }
    }

    class Bytes(private val bytes: ByteArray) : SendSource {
        override fun open(from: Long): InputStream = bytes.inputStream(from.toInt(), bytes.size - from.toInt())
        override fun close() = Unit
    }
}

/**
 * The connection to the PC on the same Wi-Fi: answers it, saves what it sends, and hands over what this phone wants to
 * send. Anything sent while the PC is away is kept here and goes out by itself when it's back.
 */
class LanLink(private val service: IslandService, val pairing: PairStore.Pairing, private val scope: CoroutineScope) :
    LanServer.Host, Closeable {

    private val server = LanServer(pairing.keys.lanKey, { service.deviceName() }, this)
    private val outDir = File(service.filesDir, "outbox").apply { mkdirs() }
    private val waiting = Collections.synchronizedMap(LinkedHashMap<String, Item>())
    private val incoming = ConcurrentHashMap<String, LanServer.Put>()
    private val asking = ConcurrentHashMap<String, LinkedBlockingQueue<Boolean>>()
    private var multicast: WifiManager.MulticastLock? = null
    @Volatile private var closed = false

    val connected: Boolean get() = server.isConnected

    fun start() {
        for (f in outDir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.lastModified() }) restore(f)
        listenForQuestions(true)
        server.start()
        // Networks come and go (a hotspot never becomes the "default network"), so membership is renewed now and then.
        scope.launch { while (isActive && !closed) { delay(60_000L); if (!connected) server.rejoin() } }
        useRelayIfAway()
    }

    fun networksChanged() = server.rejoin()
    fun tell(kind: String, fields: Map<String, Any?> = emptyMap()) = server.tell(kind, fields)
    private fun items(): List<Item> = synchronized(waiting) { waiting.values.toList() }

    /** Without this Wi-Fi drops "where is my phone?" questions while the screen is off. Only needed until connected. */
    @Synchronized
    private fun listenForQuestions(on: Boolean) {
        val held = multicast
        if (on && held == null && !closed) {
            multicast = (service.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("Island:find").apply { setReferenceCounted(false); runCatching { acquire() } }
        } else if (!on && held != null) {
            runCatching { held.release() }
            multicast = null
        }
    }

    override fun connected(pcName: String) {
        listenForQuestions(false)
        service.linkChanged(pcName)
        service.sendStatus()
        items().forEach { offer(it) }
        service.shelf.connected()
    }

    override fun disconnected() {
        if (closed) return
        service.shelf.disconnected()
        SharedTray.disconnected()
        listenForQuestions(true)
        server.rejoin()
        service.linkChanged(null)
        useRelayIfAway()
        scope.launch { delay(5_000L); if (!connected && !closed) items().forEach { it.keep() } }
    }

    override fun message(kind: String, fields: Map<String, Any?>) {
        val item = (fields["id"] as? String)?.let { waiting[it] }
        when (kind) {
            "received" -> item?.over { item.ui.delivered() }
            "refuse" -> item?.over { item.ui.failed(if (fields["why"] == "full") "Not enough space on the PC" else "The PC couldn't save it") }
            else -> service.onSignal(kind, fields, null)
        }
    }

    // ── sending ───────────────────────────────────────────────────────────────

    /** Takes over `source`. Starts at once if the PC is here, otherwise waits for it. */
    fun send(message: LanMessage, source: SendSource, ui: SendUi) {
        val item = Item(message, source, ui)
        waiting[message.id] = item
        if (connected) offer(item) else {
            ui.waitingForPc()
            scope.launch { item.keep() }
            useRelayIfAway()
        }
    }

    private fun offer(item: Item) { tell("offer", item.message.fields()) }

    /** Cancels a send that waits or runs. True if it was ours. */
    fun cancel(key: String): Boolean {
        val item = items().firstOrNull { it.ui.key == key } ?: return false
        item.ui.control.cancel()
        if (!item.running) {
            tell("withdraw", mapOf("id" to item.message.id))
            item.over { item.ui.cancelled() }
        }
        return true
    }

    /** With a relay set up too, what's still here after a moment goes that way instead of waiting for this Wi-Fi. */
    private fun useRelayIfAway() {
        if (!pairing.hasRelay) return
        scope.launch {
            delay(15_000L)
            for (item in items()) {
                if (connected || closed) return@launch
                if (item.running || waiting.remove(item.message.id) == null) continue
                service.sendThroughRelay(pairing, item.message, item.ui, item.source)
                item.forget()
            }
        }
    }

    private inner class Item(val message: LanMessage, @Volatile var source: SendSource, val ui: SendUi) : LanServer.Outgoing {
        init { Stores.sentBack.sent(message.id, ui.key) }
        @Volatile var running = false
        private val data = File(outDir, message.id)
        private val card = File(outDir, message.id + ".json")
        override val size get() = message.size

        @Synchronized
        override fun open(from: Long): InputStream? = source.open(from)?.also {
            if (!running) { running = true; service.holdAwake(true) }
            ui.sending()
        }
        override fun progress(sent: Long) = ui.progress(sent, false)
        override fun gate() = ui.control.gate()
        override fun finished(saved: Boolean, why: String) {
            if (running) { running = false; service.holdAwake(false) }
            if (message.id !in waiting) return            // over already: the PC said so on the control connection
            when {
                saved -> over { ui.delivered() }
                ui.control.cancelled -> over { ui.cancelled() }
                why.isEmpty() -> {                        // the connection broke: it continues when the PC is back
                    ui.waitingForPc()
                    if (connected) scope.launch { delay(1_500L); if (message.id in waiting) offer(this@Item) }
                }
                else -> over { ui.failed(why) }
            }
        }

        fun over(say: () -> Unit) {
            if (waiting.remove(message.id) == null) return
            say()
            forget()
        }

        @Synchronized
        fun forget() {
            card.delete()
            runCatching { source.close() }
            data.delete()
        }

        /** Copies it into Island's own storage, so it survives the app being closed while it waits. */
        @Synchronized
        fun keep() {
            if (running || card.exists() || message.id !in waiting) return
            if (message.size > outDir.usableSpace - 500L * 1024 * 1024) return   // too big: kept only while Island runs
            runCatching {
                source.open(0)!!.use { i -> data.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                if (data.length() != message.size) throw IOException("changed while copying")
                card.writeText(MiniJson.write(message.fields() + mapOf("key" to ui.key, "pair" to pairing.pairId)))
                runCatching { source.close() }
                source = SendSource.Kept(data)
            }.onFailure { card.delete(); data.delete() }
        }
    }

    private fun restore(card: File) {
        val m = runCatching { MiniJson.parse(card.readText()).asMap() }.getOrNull()
        val message = m?.let { LanMessage.of(it) }
        val data = File(outDir, card.name.removeSuffix(".json"))
        val key = m?.get("key") as? String
        val known = key != null && Stores.history(service).all().any { it.id == key && it.status == "waiting" }
        if (message == null || message.id != data.name || !known || data.length() != message.size || m["pair"] != pairing.pairId) {
            if (known) Stores.history(service).update(key!!) { it.copy(status = "failed") }   // e.g. meant for another PC
            card.delete()
            data.delete()
            return
        }
        val text = if (message.isText) data.readText() else null
        val ui = SendUi(service, key!!, message.name, message.mime, message.size, text, null, -1)
        waiting[message.id] = Item(message, SendSource.Kept(data), ui)
    }

    override fun outgoing(id: String): LanServer.Outgoing? = waiting[id] ?: service.shelf.outgoing(id)

    // ── receiving ─────────────────────────────────────────────────────────────

    /** The user's answer to "Your PC wants to send". True if it was one of ours. */
    fun answer(id: String, yes: Boolean): Boolean = asking[id]?.offer(yes) ?: false

    /** Null: the PC left before anyone answered. */
    private fun ask(m: LanMessage): Boolean? {
        val answers = LinkedBlockingQueue<Boolean>()
        asking[m.id] = answers
        service.askNotification(m.id, if (m.isText) "Text from your PC" else "Your PC wants to send",
            "${SafeName.of(m.name)} · ${formatBytes(m.size)}")
        try {
            while (connected) answers.poll(1, TimeUnit.SECONDS)?.let { return it }
            return null
        } finally {
            asking.remove(m.id)
            service.dropNotification(m.id)
        }
    }

    override fun incoming(message: LanMessage, put: LanServer.Put) {
        if (Stores.seen(service).has(message.id)) { put.refuse("have"); return }
        if (!message.isText && Together.refuses(message.after, message.rest)) { put.refuse("declined"); return }
        // The same file again: the PC is back after its connection broke, and the old one hasn't noticed yet.
        incoming.put(message.id, put)?.let { it.abort(); Thread.sleep(300) }
        try {
            val prefs = Prefs(service)
            if (!prefs.autoAccept && !SharedTray.expected(message) && prefs.resumeOf(resumeKey(message.id)) == null) {
                when (ask(message)) {
                    null -> return
                    false -> { put.refuse("declined"); return }
                    true -> Unit
                }
            }
            take(message, put)
        } finally {
            incoming.remove(message.id, put)
        }
    }

    private fun resumeKey(id: String) = "lan-$id"

    private fun take(m: LanMessage, put: LanServer.Put) {
        val name = SafeName.of(m.name)
        val meta = IslandCrypto.Meta(if (m.isText) "text" else "file", name, m.size, m.mime, m.id, m.t)
        val control = TransferControl()
        val ui = ReceiveUi(service, m.id, name, meta, service.notifId(m.id), control, Thumb.read(m.thumb),
            if (m.isText || SharedTray.expected(m)) null else Together.join(service, m.id, m.size, m.after, m.rest, control))
        control.onChange = { ui.refresh() }
        service.receiving[m.id] = control
        service.holdAwake(true)
        val prefs = Prefs(service)
        val saver = FileSaver(service)
        val resume = resumeKey(m.id)
        var target: Uri? = null
        fun drop() { target?.let { saver.discard(it) }; prefs.clearResume(resume) }
        try {
            ui.start()
            if (m.isText) {
                takeText(m, name, put, control, ui)
                return
            }
            val started = prefs.resumeOf(resume)?.first
            val have = started?.let { saver.length(it) } ?: -1L
            val goesOn = started != null && have in 0..m.size      // else: deleted or changed meanwhile, start over
            val from = if (goesOn) have else 0L
            val room = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (m.size - from > room - 64L * 1024 * 1024) {
                put.refuse("full")
                ui.failed("Not enough space on this phone")
                return
            }
            val uri = if (goesOn) started!! else saver.create(name, m.mime).uri
            target = uri
            prefs.setResume(resume, uri, 0)
            var done = from
            saver.open(uri, append = from > 0).use { out ->
                put.receive(from, { control.gate() }) { b, off, n ->
                    out.write(b, off, n)
                    done += n
                    ui.progressBytes(done)
                }
            }
            saver.finish(uri)
            prefs.clearResume(resume)
            Stores.seen(service).add(m.id, System.currentTimeMillis())
            val entry = ReceivedHistory.Entry(m.id, saver.displayName(uri) ?: name, m.size, saver.mimeFor(name, m.mime),
                System.currentTimeMillis(), uri, saver.folderLabel(), null)
            SharedTray.came(m, entry.id)
            service.remember(entry)                               // first: Copy (card, notification) finds it by id
            put.saved()
            ui.saved(entry, saver.folderLabel())
        } catch (e: TransferError) {
            drop()
            if (e.code == "declined") {
                put.refuse("declined")
                ui.declined()
            } else {
                put.abort()
                ui.failed(e.message ?: "Failed")
            }
        } catch (e: Exception) {
            if (put.broken) {
                ui.failed("Connection lost · continues by itself")   // the partial file stays for the next try
            } else {
                drop()
                put.refuse("failed")
                ui.failed(e.message ?: "Couldn't save it")
            }
        } finally {
            service.receiving.remove(m.id)
            service.holdAwake(false)
        }
    }

    private fun takeText(m: LanMessage, name: String, put: LanServer.Put, control: TransferControl, ui: ReceiveUi) {
        if (m.size > 1_048_576) {
            put.refuse("failed")
            ui.failed("Text too long")
            return
        }
        val out = ByteArrayOutputStream()
        put.receive(0, { control.gate() }) { b, off, n -> out.write(b, off, n) }
        Stores.seen(service).add(m.id, System.currentTimeMillis())
        val text = String(out.toByteArray(), Charsets.UTF_8)
        val entry = ReceivedHistory.Entry(m.id, name, m.size, "text/plain", System.currentTimeMillis(), null, null,
            text.take(ReceivedHistory.TEXT_MAX))
        service.remember(entry)
        put.saved()
        ui.text(entry.copy(text = text))
    }

    /** Forgets everything that waits, and tells the PC if it's here. */
    fun unpair() {
        for (item in items()) item.over { item.ui.failed("Unpaired") }
        if (tell("unpair")) Thread.sleep(400)
    }

    /** This PC is gone for good: nothing meant for it may reach the next one. */
    fun discard() {
        for (item in items()) {
            item.ui.control.cancel()
            item.over { item.ui.failed("This PC was disconnected") }
        }
    }

    override fun close() {
        closed = true
        listenForQuestions(false)
        server.close()
    }
}
