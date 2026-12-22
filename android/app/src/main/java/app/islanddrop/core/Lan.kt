package app.islanddrop.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Talking to the PC directly on the same Wi-Fi (PROTOCOL.md "Same Wi-Fi"): the phone listens, the PC calls.
// Plain Kotlin, tested against the mod's own code in LanTest.

object Lan {
    const val PORT = 47825
    const val GROUP = "239.255.77.77"
    const val MAX_DATA = 1024 * 1024
    const val MAX_THUMB = 48 * 1024
    const val MAX_FRAME = 1 + MAX_DATA + IslandCrypto.TAG
    val ID = Regex("^[A-Za-z0-9_-]{11}$")

    fun newId(): String = IslandCrypto.b64u(IslandCrypto.randomBytes(8))

    fun tag(key: ByteArray, label: String, vararg data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(label.toByteArray(Charsets.US_ASCII))
        for (d in data) mac.update(d)
        return mac.doFinal()
    }

    private val QUESTION = "ISLQ".toByteArray(Charsets.US_ASCII) + 1
    private val ANSWER = "ISLA".toByteArray(Charsets.US_ASCII) + 1

    /** The answer to a "where is my phone?" question, or null if it isn't from our PC. */
    fun answer(key: ByteArray, question: ByteArray, len: Int, tcpPort: Int): ByteArray? {
        if (len != 37 || !question.copyOf(5).contentEquals(QUESTION)) return null
        val nonce = question.copyOfRange(5, 21)
        if (!MessageDigest.isEqual(question.copyOfRange(21, 37), tag(key, "find", nonce).copyOf(16))) return null
        val port = byteArrayOf((tcpPort shr 8).toByte(), tcpPort.toByte())
        return ANSWER + port + tag(key, "here", nonce, port).copyOf(16)
    }
}

/** One message on the way, as its sender describes it. `thumb`: a small picture of it, to show while it's on its way. `after`, `rest`: how many files come right behind it, and their bytes. */
class LanMessage(val id: String, val isText: Boolean, val name: String, val size: Long, val mime: String, val t: Long,
                 val thumb: ByteArray? = null, val after: Int = 0, val rest: Long = 0) {
    fun fields(): Map<String, Any?> = linkedMapOf<String, Any?>("id" to id, "type" to if (isText) "text" else "file", "name" to name,
        "size" to size, "mime" to mime, "t" to t).also { if (thumb != null && thumb.size <= Lan.MAX_THUMB) it["thumb"] = IslandCrypto.b64u(thumb) }

    fun with(thumb: ByteArray?) = LanMessage(id, isText, name, size, mime, t, thumb)

    companion object {
        /** Null if anything is missing or odd: these values come from the other side. */
        fun of(m: Map<String, Any?>): LanMessage? {
            val id = (m["id"] as? String)?.takeIf { Lan.ID.matches(it) } ?: return null
            val size = m["size"] as? Double ?: return null
            if (!(size >= 0 && size <= 9.007e15) || size != Math.floor(size)) return null
            val t = (m["t"] as? Double)?.takeIf { Math.abs(it) <= 9.007e15 } ?: 0.0
            return LanMessage(id, m["type"] == "text", m["name"] as? String ?: "file", size.toLong(),
                (m["mime"] as? String)?.take(200) ?: "application/octet-stream", t.toLong(),
                (m["thumb"] as? String)?.takeIf { it.length <= Lan.MAX_THUMB * 4 / 3 + 4 }
                    ?.let { runCatching { IslandCrypto.unb64u(it) }.getOrNull() }?.takeIf { it.isNotEmpty() },
                (m["after"] as? Double)?.takeIf { it in 0.0..9999.0 }?.toInt() ?: 0, (m["rest"] as? Double)?.takeIf { it in 0.0..9.007e15 }?.toLong() ?: 0)
        }
    }
}

/**
 * The encrypted connection (the phone's end): frames in order, each one sealed with its direction's key and a counter.
 * Reading and writing may happen on two threads; writes from several threads are kept apart.
 */
class LanChannel private constructor(private val socket: Socket, readKey: ByteArray, writeKey: ByteArray) : Closeable {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()
    private val readKey = SecretKeySpec(readKey, "AES")
    private val writeKey = SecretKeySpec(writeKey, "AES")
    private val opener = Cipher.getInstance("AES/GCM/NoPadding")
    private val sealer = Cipher.getInstance("AES/GCM/NoPadding")
    private var readCount = 0L
    private var writeCount = 0L
    private val writeLock = Any()
    private val frame = ByteArray(Lan.MAX_FRAME)
    private val sealed = ByteArray(4 + Lan.MAX_FRAME)

    /** The last frame read. `data` is reused by the next read. */
    val data = ByteArray(Lan.MAX_FRAME)
    var dataLength = 0
        private set

    private fun nonce(counter: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(counter).array())

    /**
     * The next frame: a JSON object, or null when it was file bytes (then in data[1 until 1 + dataLength]).
     * `waiting` runs about once a second while nothing arrives and may throw to give up.
     */
    fun read(waiting: (Long) -> Unit): Map<String, Any?>? {
        fill(input, frame, 4, waiting = waiting)
        val len = ByteBuffer.wrap(frame, 0, 4).int
        if (len < 1 + IslandCrypto.TAG || len > Lan.MAX_FRAME) throw IOException("bad frame")
        fill(input, frame, len, waiting = waiting)
        opener.init(Cipher.DECRYPT_MODE, readKey, nonce(readCount++))
        val n = try { opener.doFinal(frame, 0, len, data, 0) } catch (e: Exception) { throw IOException("frame failed its check") }
        dataLength = n - 1
        return when (data[0].toInt().toChar()) {
            'D' -> null
            'J' -> runCatching { MiniJson.parse(String(data, 1, dataLength, Charsets.UTF_8)).asMap() }
                .getOrElse { throw IOException("bad message") }
            else -> throw IOException("bad frame type")
        }
    }

    fun send(fields: Map<String, Any?>) {
        val body = MiniJson.write(fields).toByteArray(Charsets.UTF_8)
        val plain = ByteArray(1 + body.size)
        body.copyInto(plain, 1)
        write('J', plain, body.size)
    }

    fun send(kind: String, vararg more: Pair<String, Any?>) = send(mapOf("kind" to kind) + more)

    /** File bytes, in buf[1 until 1 + len]: buf[0] is used for the frame's type, so nothing has to be copied. */
    fun sendData(buf: ByteArray, len: Int) = write('D', buf, len)

    private fun write(type: Char, buf: ByteArray, len: Int) {
        require(len <= Lan.MAX_DATA) { "frame too big" }
        synchronized(writeLock) {
            buf[0] = type.code.toByte()
            sealer.init(Cipher.ENCRYPT_MODE, writeKey, nonce(writeCount++))
            val n = sealer.doFinal(buf, 0, 1 + len, sealed, 4)
            ByteBuffer.wrap(sealed, 0, 4).putInt(n)
            output.write(sealed, 0, 4 + n)
        }
    }

    /** Says goodbye properly: what we sent last still arrives even if the other side was in the middle of sending. */
    fun finish() {
        runCatching {
            socket.shutdownOutput()
            val until = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < until) {
                try { if (input.read(frame, 0, frame.size) < 0) break } catch (e: SocketTimeoutException) { continue }
            }
        }
        close()
    }

    override fun close() { runCatching { socket.close() } }

    companion object {
        /**
         * Fills buf[0 until len], calling `waiting(ms without a byte)` about once a second while nothing comes.
         * `deadline` (System.nanoTime) holds however the bytes trickle in.
         */
        private fun fill(input: InputStream, buf: ByteArray, len: Int, deadline: Long? = null, waiting: (Long) -> Unit) {
            var got = 0
            var since = System.nanoTime()
            while (got < len) {
                if (deadline != null && System.nanoTime() - deadline > 0) throw IOException("too slow")
                val r = try { input.read(buf, got, len - got) } catch (e: SocketTimeoutException) {
                    waiting((System.nanoTime() - since) / 1_000_000)
                    continue
                }
                if (r < 0) throw IOException("closed")
                got += r
                since = System.nanoTime()
            }
        }

        /** The phone's half of the handshake. Null if the caller doesn't know the pairing secret. */
        fun accept(socket: Socket, key: ByteArray): LanChannel? {
            socket.soTimeout = 1_000
            socket.tcpNoDelay = true
            val deadline = System.nanoTime() + 10_000_000_000L
            val hello = ByteArray(36)
            fill(socket.getInputStream(), hello, 36, deadline) {}
            if (!hello.copyOf(4).contentEquals("ISL1".toByteArray(Charsets.US_ASCII))) return null
            val np = hello.copyOfRange(4, 36)
            val nq = IslandCrypto.randomBytes(32)
            socket.getOutputStream().write(nq + Lan.tag(key, "phone", np, nq))
            val proof = ByteArray(32)
            fill(socket.getInputStream(), proof, 32, deadline) {}
            if (!MessageDigest.isEqual(proof, Lan.tag(key, "pc", np, nq))) return null
            return LanChannel(socket, readKey = Lan.tag(key, "to-phone", np, nq), writeKey = Lan.tag(key, "to-pc", np, nq))
        }
    }
}

/** Listens for the paired PC while it's running. Callbacks come on its own threads. */
class LanServer(private val key: ByteArray, private val name: () -> String, private val host: Host,
                private val port: Int = Lan.PORT, private val address: InetAddress? = null) : Closeable {
    interface Host {
        fun connected(pcName: String)
        fun disconnected()
        /** A message on the control connection other than hello / ping. */
        fun message(kind: String, fields: Map<String, Any?>)
        /** The PC sends something: answer through `put`. Runs until that transfer is over. */
        fun incoming(message: LanMessage, put: Put)
        /** The PC fetches something offered, or null if it isn't there any more. */
        fun outgoing(id: String): Outgoing?
    }

    interface Outgoing {
        val size: Long
        /** The bytes from `from` on, or null if they can't be read. */
        fun open(from: Long): InputStream?
        fun progress(sent: Long)
        /** Once a frame and about once a second while waiting; throws to stop. */
        fun gate()
        fun finished(saved: Boolean, why: String)
    }

    /** One message coming in. */
    inner class Put internal constructor(private val message: LanMessage, private val ch: LanChannel) {
        /** The connection itself failed (as opposed to saving the file): the PC tries again from where it got to. */
        @Volatile var broken = false
            private set

        fun refuse(why: String) { runCatching { ch.send("no", "why" to why); ch.finish() } }
        fun abort() { broken = true; ch.close() }

        /** Takes the bytes from `from` on. `gate` runs before every read and while waiting: block in it to pause. */
        fun receive(from: Long, gate: () -> Unit, sink: (ByteArray, Int, Int) -> Unit) {
            ch.send("go", "from" to from)
            var have = from
            while (have < message.size) {
                gate()
                val json = try { ch.read { idle -> gate(); alive(idle) } } catch (e: TransferError) { throw e } catch (e: IOException) {
                    broken = true
                    throw e
                }
                if (json != null) {
                    if (json["kind"] == "cancel") throw TransferError("gone", "Cancelled on the PC")
                    continue
                }
                if (ch.dataLength < 1 || have + ch.dataLength > message.size) throw TransferError("crypto", "Wrong size")
                sink(ch.data, 1, ch.dataLength)
                have += ch.dataLength
            }
        }

        fun saved() { runCatching { ch.send("saved"); ch.finish() } }
    }

    @Volatile private var closed = false
    @Volatile private var control: LanChannel? = null
    @Volatile private var udp: MulticastSocket? = null
    private var tcp: ServerSocket? = null
    private val connections = AtomicInteger()             // of our PC
    private val strangers = LinkedHashSet<Socket>()       // not proved yet, oldest first
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "island-lan").apply { isDaemon = true } }
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "island-lan-send").apply { isDaemon = true } }
    private val open = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())

    val isConnected: Boolean get() = control != null

    /** A transfer waits as long as the PC is there; without it, a silent connection ends after a while. */
    private fun alive(idleMs: Long) {
        if (closed) throw IOException("closed")
        if (idleMs > (if (isConnected) 120_000L else 20_000L)) throw IOException("the PC went silent")
    }

    fun start() {
        val server = runCatching { listen(port) }.getOrElse { listen(0) }   // the PC is told the port, so any will do
        tcp = server
        threads.execute {
            while (!closed) {
                val s = try { server.accept() } catch (e: IOException) { if (closed) return@execute; Thread.sleep(200); continue }
                open.add(s)
                letIn(s)
                threads.execute {
                    try { serve(s) } catch (_: Exception) { } finally {
                        open.remove(s)
                        synchronized(strangers) { strangers.remove(s) }
                        runCatching { s.close() }
                    }
                }
            }
        }
        threads.execute { answerQuestions(server.localPort) }
    }

    /**
     * Anyone on this Wi-Fi can open connections. Those that haven't proved they know the secret get a few places of their
     * own, and the oldest makes room for a new one, so they can't keep the PC out.
     */
    private fun letIn(s: Socket) {
        val out = synchronized(strangers) {
            strangers.add(s)
            val neighbours = strangers.filter { it.inetAddress == s.inetAddress }
            val oldest = if (neighbours.size > MAX_STRANGERS_EACH) neighbours.first()
                else if (strangers.size > MAX_STRANGERS) strangers.first() else null
            oldest?.also { strangers.remove(it) }
        }
        runCatching { out?.close() }
    }

    private fun listen(p: Int) = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(address, p))
    }

    private fun answerQuestions(tcpPort: Int) {
        val buf = ByteArray(128)
        while (!closed) {
            try {
                MulticastSocket(null).use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(address, port))
                    udp = s
                    rejoin()
                    while (!closed) {
                        val p = DatagramPacket(buf, buf.size)
                        s.receive(p)
                        val a = Lan.answer(key, p.data, p.length, tcpPort) ?: continue
                        runCatching { s.send(DatagramPacket(a, a.size, p.socketAddress)) }
                    }
                }
            } catch (e: Exception) {
                udp = null
                if (!closed) runCatching { Thread.sleep(5_000) }   // the port is taken, or the network went away
            }
        }
    }

    /** Call when the phone's networks change: multicast only reaches networks joined by name. */
    fun rejoin() {
        val s = udp ?: return
        val group = InetSocketAddress(InetAddress.getByName(Lan.GROUP), port)
        runCatching {
            for (n in NetworkInterface.getNetworkInterfaces()) {
                if (!n.isUp || n.isLoopback || n.inetAddresses.asSequence().none { it is Inet4Address }) continue
                runCatching { s.leaveGroup(group, n) }
                runCatching { s.joinGroup(group, n) }
            }
        }
    }

    private fun serve(s: Socket) {
        val ch = LanChannel.accept(s, key) ?: return
        synchronized(strangers) { strangers.remove(s) }
        if (connections.incrementAndGet() > MAX_CONNECTIONS) { connections.decrementAndGet(); return }
        try { serve(ch) } finally { connections.decrementAndGet() }
    }

    private fun serve(ch: LanChannel) {
        val first = ch.read { if (it > 10_000) throw IOException("too slow") } ?: return
        when (first["kind"]) {
            "control" -> control(ch)
            "put" -> LanMessage.of(first)?.let { host.incoming(it, Put(it, ch)) }
            "get" -> give(ch, first)
        }
    }

    private fun control(ch: LanChannel) {
        synchronized(this) {
            control?.close()      // the PC restarted or changed networks: the newest connection is the real one
            control = ch
        }
        var greeted = false
        try {
            ch.send("hello", "name" to name())
            while (true) {
                val m = ch.read { idle -> if (idle > 40_000) throw IOException("silent") } ?: throw IOException("unexpected data")
                when (val kind = m["kind"] as? String) {
                    null -> continue
                    "hello" -> { greeted = true; host.connected(cleanName(m["name"] as? String)) }
                    "ping" -> ch.send("pong")
                    else -> host.message(kind, m)
                }
            }
        } catch (_: IOException) {
        } finally {
            val mine = synchronized(this) { (control === ch).also { if (it) control = null } }
            ch.close()
            if (mine && greeted && !closed) host.disconnected()
        }
    }

    private fun cleanName(raw: String?): String =
        raw.orEmpty().filter { !it.isISOControl() }.trim().take(40).ifEmpty { "Your PC" }

    private fun give(ch: LanChannel, ask: Map<String, Any?>) {
        val out = (ask["id"] as? String)?.takeIf { Lan.ID.matches(it) }?.let { host.outgoing(it) }
        val from = (ask["from"] as? Double)?.toLong() ?: 0L
        val input = if (out != null && from in 0..out.size) runCatching { out.open(from) }.getOrNull() else null
        if (out == null || input == null) {
            ch.send("no", "why" to "gone")
            ch.finish()
            out?.finished(false, "Can't read it any more")
            return
        }
        var saved = false
        var why = "Connection lost"
        try {
            input.use {
                ch.send("go", "size" to out.size)
                val buf = ByteArray(1 + Lan.MAX_DATA)
                var sent = from
                out.progress(sent)
                while (sent < out.size) {
                    out.gate()
                    val want = minOf(Lan.MAX_DATA.toLong(), out.size - sent).toInt()
                    var n = 0
                    while (n < want) {
                        val r = it.read(buf, 1 + n, want - n)
                        if (r < 0) throw TransferError("relay", "The file got shorter while sending")
                        n += r
                    }
                    ch.sendData(buf, n)
                    sent += n
                    out.progress(sent)
                }
            }
            // All of it is on its way; the PC says when it's really on disk (it may be asking where to save it).
            val reply = ch.read { idle -> out.gate(); if (!isConnected && idle > 20_000) throw IOException("the PC went silent") }
            saved = reply?.get("kind") == "saved" || reply?.get("why") == "have"
            if (!saved) why = if (reply?.get("why") == "full") "Not enough space on the PC" else "The PC couldn't save it"
            ch.finish()
        } catch (e: TransferError) {
            why = e.message ?: "Cancelled"
            runCatching { ch.send("cancel"); ch.finish() }
        } catch (e: IOException) {
            // the connection broke: the PC asks for the rest when it's back
            out.finished(false, "")
            return
        }
        out.finished(saved, why)
    }

    /** Sends one message to the PC; false if it isn't connected. Never blocks the caller. */
    fun tell(kind: String, fields: Map<String, Any?> = emptyMap()): Boolean {
        val ch = control ?: return false
        return runCatching {
            writer.execute { runCatching { ch.send(mapOf("kind" to kind) + fields) }.onFailure { ch.close() } }
        }.isSuccess
    }

    override fun close() {
        closed = true
        runCatching { tcp?.close() }
        runCatching { udp?.close() }
        for (s in open) runCatching { s.close() }
        threads.shutdown()
        writer.shutdown()
    }

    private companion object { 
        const val MAX_CONNECTIONS = 16
        const val MAX_STRANGERS = 16
        const val MAX_STRANGERS_EACH = 4
    }
}
