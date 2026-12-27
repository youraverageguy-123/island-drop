package app.islanddrop.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The phone's same-Wi-Fi code against the mod's own (mod/test/lan_test.cpp, built by `node mod/test/lan.mjs`), over
 * this computer's loopback address. Skipped when that program hasn't been built.
 */
class LanTest {
    private val exe = File(System.getenv("REPO_ROOT") ?: "../..", "mod/test/build/lan_test.exe")
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val pairId = IslandCrypto.b64u(IslandCrypto.randomBytes(16))
    private val secret = IslandCrypto.b64u(IslandCrypto.randomBytes(32))
    private val key = IslandCrypto.derive(secret).lanKey
    /** Free for both: where only UDP is, the phone would listen for TCP on another port than the one the test calls. */
    private val port = generateSequence { DatagramSocket(0, loopback).use { it.localPort } }
        .first { p -> runCatching { java.net.ServerSocket(p, 1, loopback).close() }.isSuccess }
    private val events = CopyOnWriteArrayList<String>()
    private lateinit var server: LanServer
    private var onPut: (LanMessage, LanServer.Put) -> Unit = { _, p -> p.refuse("declined") }
    private var onGet: (String) -> LanServer.Outgoing? = { null }

    private fun byte(i: Long): Byte = ((i * 2654435761L) ushr 13).toByte()

    private val host = object : LanServer.Host {
        override fun connected(pcName: String) { events.add("connected $pcName") }
        override fun disconnected() { events.add("disconnected") }
        override fun message(kind: String, fields: Map<String, Any?>) { events.add(kind) }
        override fun incoming(message: LanMessage, put: LanServer.Put) = onPut(message, put)
        override fun outgoing(id: String) = onGet(id)
    }

    @Before fun start() {
        assumeTrue("build mod/test/lan_test.exe first (node mod/test/lan.mjs)", exe.exists())
        server = LanServer(key, { "Test phone" }, host, port, loopback).also { it.start() }
        Thread.sleep(150)
    }

    @After fun stop() { if (::server.isInitialized) server.close() }

    private fun pc(vararg args: String): String {
        val p = ProcessBuilder(listOf(exe.path, "$pairId.$secret", "$port") + args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }

    @Test fun `finds the phone, and only with the right secret`() {
        assertTrue(pc("find").startsWith("found "))
        assertEquals("found=0 connected=0", pc("wrong-key"))
        val question = "ISLQ".toByteArray() + 1 + IslandCrypto.randomBytes(32)
        assertNull(Lan.answer(key, question, 37, 1))
        assertNull(Lan.answer(key, question, 36, 1))
    }

    @Test fun `a caller without the secret gets no further than the handshake`() {
        assertEquals("answered 64 bytes then hung up", pc("tamper"))
        assertTrue(events.isEmpty())
    }

    /** A caller that knows the secret unless told otherwise, speaking raw bytes. */
    private inner class Raw(key: ByteArray = this@LanTest.key, label: String = "pc") {
        val s = java.net.Socket(loopback, port).apply { soTimeout = 15_000 }
        private val np = IslandCrypto.randomBytes(32)
        private val nq: ByteArray
        private var count = 0L
        init {
            s.getOutputStream().write("ISL1".toByteArray() + np)
            nq = s.getInputStream().readNBytes(64).copyOf(32)
            s.getOutputStream().write(Lan.tag(key, label, np, nq))
        }
        private val seal = javax.crypto.spec.SecretKeySpec(Lan.tag(key, "to-phone", np, nq), "AES")
        fun frame(text: String): ByteArray {
            val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            c.init(1, seal, javax.crypto.spec.GCMParameterSpec(128, java.nio.ByteBuffer.allocate(12).putInt(0).putLong(count++).array()))
            val sealed = c.doFinal(text.toByteArray())
            return java.nio.ByteBuffer.allocate(4).putInt(sealed.size).array() + sealed
        }
        fun send(b: ByteArray) = s.getOutputStream().write(b)
        /** True once the phone hung up. */
        fun hungUp(): Boolean = try { while (s.getInputStream().read() >= 0) Unit; true } catch (e: java.net.SocketTimeoutException) { false } catch (e: IOException) { true }
    }

    @Test fun `hostile callers are hung up on, and nothing reaches the app`() {
        val put = """J{"kind":"put","id":"abcdefghijk","type":"file","name":"a","size":1000}"""
        val got = ByteArrayOutputStream()
        onPut = { _, p -> try { p.receive(0, {}) { b, off, n -> got.write(b, off, n) }; p.saved(); events.add("saved") } catch (_: IOException) { } catch (_: TransferError) { } }
        val half = "D" + "a".repeat(500)
        val attacks = mapOf<String, (Raw) -> Unit>(
            "changed on the way" to { r -> r.send(r.frame(put).also { it[30] = (it[30].toInt() xor 1).toByte() }) },
            "2 GB frame" to { r -> r.send(byteArrayOf(127, -1, -1, -1)) },
            "negative length" to { r -> r.send(byteArrayOf(-1, -1, -1, -1)) },
            "too short" to { r -> r.send(byteArrayOf(0, 0, 0, 3, 1, 2, 3)) },
            "sent twice" to { r -> r.send(r.frame(put)); val f = r.frame(half); r.send(f); r.send(f) },
            "swapped" to { r -> r.send(r.frame(put)); val a = r.frame(half); r.send(r.frame(half)); r.send(a) },
            "more than promised" to { r -> r.send(r.frame(put)); r.send(r.frame("D" + "a".repeat(1001))) },
            "empty piece" to { r -> r.send(r.frame(put)); r.send(r.frame("D")) },
            "endless nesting" to { r -> r.send(r.frame("J" + "[".repeat(900_000))) },
            "unknown type" to { r -> r.send(r.frame("X")) },
            "odd id" to { r -> r.send(r.frame("""J{"kind":"get","id":"../../a","from":0}""")) },
            "negative start" to { r -> r.send(r.frame("""J{"kind":"get","id":"abcdefghijk","from":-5}""")) },
        )
        for ((name, attack) in attacks) {
            val r = Raw()
            runCatching { attack(r) }
            assertTrue(name, r.hungUp())
        }
        assertTrue("wrong key", Raw(IslandCrypto.randomBytes(32)).hungUp())
        assertTrue("our own label sent back", Raw(label = "phone").hungUp())
        assertTrue("$events", events.isEmpty())
        val r = Raw()                                              // and a well-behaved one still works
        r.send(r.frame(put)); r.send(r.frame(half)); r.send(r.frame(half))
        for (i in 0 until 40) if (events.isEmpty()) Thread.sleep(50)
        assertEquals(listOf("saved"), events)
    }

    @Test fun `strangers holding connections can't keep the PC out`() {
        onPut = { _, put -> put.receive(0, {}) { _, _, _ -> }; put.saved() }
        val silent = List(60) { java.net.Socket(loopback, port) }
        assertTrue(pc("put", Lan.newId(), "1000", "a.bin").startsWith("result=ok"))
        Thread.sleep(300)
        val open = silent.count { it.soTimeout = 20; try { it.getInputStream().read() >= 0 } catch (e: java.net.SocketTimeoutException) { true } catch (e: IOException) { false } }
        assertTrue("$open still open", open <= 4)
        silent.forEach { it.close() }

        val drip = java.net.Socket(loopback, port)                 // a byte now and then doesn't buy more time
        val t0 = System.nanoTime()
        runCatching { for (b in "ISL1".toByteArray() + ByteArray(31)) { drip.getOutputStream().write(b.toInt()); Thread.sleep(500) } }
        val seconds = (System.nanoTime() - t0) / 1e9
        assertTrue("$seconds s", seconds < 13)
    }

    @Test fun `receives a file whole, then says it already has it`() {
        val id = Lan.newId()
        val size = 5_300_017L
        val got = ByteArrayOutputStream()
        val have = HashSet<String>()
        onPut = { m, put ->
            if (m.id in have) put.refuse("have") else {
                assertEquals("photo é.jpg" to "image/jpeg", m.name to m.mime)
                assertEquals(size, m.size)
                put.receive(0, {}) { b, off, n -> got.write(b, off, n) }
                have.add(m.id)
                put.saved()
            }
        }
        assertTrue(pc("put", id, "$size", "photo \u00e9.jpg").startsWith("result=ok from=0 done=$size").also { if (!it) println(events) })
        val bytes = got.toByteArray()
        assertEquals(size, bytes.size.toLong())
        assertTrue(bytes.indices.all { bytes[it] == byte(it.toLong()) })
        assertTrue(pc("put", id, "$size", "photo \u00e9.jpg").startsWith("result=ok"))
        assertEquals(size, got.size().toLong())
    }

    @Test fun `an empty file and a broken connection that continues where it stopped`() {
        val got = ByteArrayOutputStream()
        onPut = { m, put ->
            try {
                put.receive(got.size().toLong(), {}) { b, off, n -> got.write(b, off, n) }
                put.saved()
            } catch (e: IOException) { events.add("broke ${m.name}") }
        }
        assertTrue(pc("put", Lan.newId(), "0", "empty.txt").startsWith("result=ok"))
        val id = Lan.newId()
        assertTrue(pc("put", id, "6000000", "big.bin", "3000000", "break").startsWith("result=network"))
        for (i in 0 until 50) if (events.isEmpty()) Thread.sleep(50)
        assertEquals(listOf("broke big.bin"), events)
        val before = got.size()
        assertTrue(before in 1..4_000_000)
        assertTrue(pc("put", id, "6000000", "big.bin").startsWith("result=ok from=$before"))
        val bytes = got.toByteArray()
        assertTrue(bytes.size == 6_000_000 && bytes.indices.all { bytes[it] == byte(it.toLong()) })
    }

    @Test fun `declined half way, cancelled on the PC, and paused`() {
        var taken = 0L
        onPut = { _, put ->
            try {
                put.receive(0, { if (taken > 2_000_000) throw TransferError("declined", "Declined") }) { _, _, n -> taken += n }
            } catch (e: TransferError) { put.refuse("declined") }
        }
        val r = pc("put", Lan.newId(), "400000000", "movie.mkv")
        assertTrue(r, r.startsWith("result=declined"))

        val cancelled = CountDownLatch(1)
        onPut = { _, put ->
            try { put.receive(0, {}) { _, _, _ -> } } catch (e: TransferError) { if (e.code == "gone") cancelled.countDown() }
        }
        assertTrue(pc("put", Lan.newId(), "20000000", "a.bin", "5000000", "cancel").startsWith("result=cancelled"))
        assertTrue(cancelled.await(3, TimeUnit.SECONDS))

        var paused = false
        onPut = { _, put ->
            put.receive(0, { if (!paused) { paused = true; Thread.sleep(2_500) } }) { _, _, _ -> }
            put.saved()
        }
        assertTrue(pc("put", Lan.newId(), "90000000", "b.bin").startsWith("result=ok"))
        assertTrue(paused)
    }

    private inner class Source(override val size: Long, val stopAt: Long = Long.MAX_VALUE) : LanServer.Outgoing {
        @Volatile var sent = 0L
        val end = CountDownLatch(1)
        var result = ""
        override fun open(from: Long): InputStream = object : InputStream() {
            var at = from
            override fun read(): Int = if (at < size) byte(at++).toInt() and 255 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at >= size) return -1
                val n = minOf(len.toLong(), size - at).toInt()
                if (size <= 100 shl 20) for (i in 0 until n) b[off + i] = byte(at + i)
                at += n
                return n
            }
        }
        override fun progress(sent: Long) { this.sent = sent }
        override fun gate() { if (sent >= stopAt) throw TransferError("declined", "Cancelled") }
        override fun finished(saved: Boolean, why: String) { result = if (saved) "saved" else "failed:$why"; end.countDown() }
    }

    @Test fun `the PC fetches what the phone offers`() {
        val id = Lan.newId()
        val src = Source(7_654_321)
        onGet = { if (it == id) src else null }
        assertTrue(pc("get", id, "7654321", "0").startsWith("result=ok got=7654321 wrong=0"))
        assertTrue(src.end.await(3, TimeUnit.SECONDS))
        assertEquals("saved", src.result)
        assertTrue(pc("get", id, "7654321", "7000000").startsWith("result=ok got=7654321 wrong=0"))   // the rest of it
        assertTrue(pc("get", Lan.newId(), "10", "0").startsWith("result=gone"))
        assertTrue(pc("get", id, "10", "0").startsWith("result=size"))                                  // not what was offered

        val stopped = Source(60_000_000, stopAt = 4_000_000)
        onGet = { stopped }
        assertTrue(pc("get", id, "60000000", "0").startsWith("result=cancelled"))
        assertTrue(stopped.end.await(3, TimeUnit.SECONDS))
        assertEquals("failed:Cancelled", stopped.result)
    }

    @Test fun `stays connected and passes messages both ways`() {
        val m = LanMessage(Lan.newId(), false, "holiday.mp4", 123_456_789_012, "video/mp4", 5)
        Thread {
            for (i in 0 until 60) if (events.size < 2) Thread.sleep(50)
            assertTrue(server.isConnected)
            assertTrue(server.tell("offer", m.fields()))
            server.tell("offer", m.with(ByteArray(48_000) { it.toByte() }).fields())
            server.tell("offer", m.with(ByteArray(Lan.MAX_THUMB + 1)).fields())     // too big: goes without
            server.tell("bye")
        }.start()
        val out = pc("control").lines().map { it.trim() }
        assertEquals(listOf("hello Test phone", "pong", "offer ${m.id} ${m.size} ${m.name} thumb=0",
            "offer ${m.id} ${m.size} ${m.name} thumb=48000", "offer ${m.id} ${m.size} ${m.name} thumb=0", "bye"), out)
        for (i in 0 until 40) if (events.size < 3) Thread.sleep(50)
        assertEquals(listOf("connected TEST PC é", "ring", "disconnected"), events)
        assertFalse(server.isConnected)
        assertFalse(server.tell("bye"))
    }

    @Test fun `hears later that the PC disconnected it, and hanging up says so`() {
        assertEquals("told=0", pc("goodbye", "1200"))                 // heard, but it stays: the PC will ask again
        assertTrue("unpair" in events)
        events.clear()
        Thread {
            for (i in 0 until 100) if ("unpair" !in events) Thread.sleep(20)
            server.close()                                            // what the app does once it has forgotten the PC
        }.start()
        assertEquals("told=1", pc("goodbye", "6000"))
    }

    @Test fun `a small picture comes with the file`() {
        val sizes = CopyOnWriteArrayList<Int>()
        onPut = { m, put ->
            sizes.add(m.thumb?.size ?: -1)
            assertTrue(m.thumb?.all { it == 0xA7.toByte() } ?: true)
            put.receive(0, {}) { _, _, _ -> }
            put.saved()
        }
        for (extra in listOf("thumb3000", "thumb49152", "thumb49153", "")) {
            assertTrue(pc("put", Lan.newId(), "1000", "a.jpg", "99999", extra).startsWith("result=ok"))
        }
        assertEquals(listOf(3000, 49152, -1, -1), sizes)
    }

    @Test fun `speed with encryption, on this computer`() {
        onPut = { _, put -> put.receive(0, {}) { _, _, _ -> }; put.saved() }
        val src = Source(800_000_000)
        onGet = { src }
        println("PC to phone: " + pc("put", Lan.newId(), "800000000", "speed.bin"))
        println("phone to PC: " + pc("get", Lan.newId(), "800000000", "0"))
    }

    @Test fun `odd messages are refused`() {
        val good = mapOf("id" to "abcdefghijk", "size" to 5.0, "name" to "a")
        assertEquals(5L, LanMessage.of(good)?.size)
        for (bad in listOf("id" to "../../etc/pw", "id" to 4.0, "size" to -1.0, "size" to 1.5, "size" to Double.NaN, "size" to "5")) {
            assertNull("$bad", LanMessage.of(good + bad))
        }
        assertEquals(IslandCrypto.PairLink("", pairId, secret), IslandCrypto.parsePairLink("island://p#$pairId.$secret"))
        assertEquals("https://a.b", IslandCrypto.parsePairLink("https://a.b/p#$pairId.$secret")?.base)
        assertNull(IslandCrypto.parsePairLink("island://evil/p#$pairId.$secret"))
    }
}
