package app.islanddrop.core

import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** End to end against a running relay (BASE=http://127.0.0.1:8787), with Node playing the PC. */
class RelayE2ETest {
    private val base = System.getenv("BASE").orEmpty().trimEnd('/')
    private lateinit var secret: String
    private lateinit var pairId: String
    private lateinit var keys: IslandCrypto.Keys
    private lateinit var relay: Relay

    private fun sha(b: ByteArray) = IslandCrypto.hex(MessageDigest.getInstance("SHA-256").digest(b))

    @Before fun pair() {
        Assume.assumeTrue("set BASE to a running relay", base.isNotEmpty())
        Node.assumeAvailable()
        pairId = IslandCrypto.b64u(IslandCrypto.randomBytes(16))
        secret = IslandCrypto.b64u(IslandCrypto.randomBytes(32))
        keys = IslandCrypto.derive(secret)
        assertEquals(200, Relay.register(base, pairId, keys.authHash))
        relay = Relay(base, pairId, keys.authToken)
    }

    private fun inboxMeta(): Pair<InboxItem, IslandCrypto.Meta> {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            relay.inbox("phone").firstOrNull()?.let { return it to IslandCrypto.decryptMeta(keys.encKey, it.meta, "phone") }
            Thread.sleep(200)
        }
        throw AssertionError("nothing in the phone's inbox")
    }

    @Test fun receivesWhatThePcSendsWithAPush() {
        val pushed = CountDownLatch(1)
        val ws = relay.websocket(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { if (text.contains("\"new\"")) pushed.countDown() }
        })
        Thread.sleep(800)
        val sent = Node.run("pc-send", base, pairId, secret, (20 * 1024 * 1024 + 77).toString(), "movie part.mkv")
        assertTrue("WebSocket 'new' push", pushed.await(10, TimeUnit.SECONDS))
        ws.close(1000, null)
        val (item, meta) = inboxMeta()
        assertEquals("movie part.mkv", meta.name)
        val out = ByteArrayOutputStream()
        val seen = mutableListOf<Int>()
        Transfers.receive(relay, keys.encKey, item.id, meta, { out.write(it) }, { d, _ -> seen.add(d) })
        assertEquals(sent["sha"], sha(out.toByteArray()))
        assertEquals(listOf(1, 2, 3), seen)
        assertTrue("deleted from the relay after saving", relay.inbox("phone").isEmpty())
    }

    @Test fun sendsToThePc() {
        val data = ByteArray(9 * 1024 * 1024 + 5) { (it * 7 + 1).toByte() }
        val receiver = Node.start("pc-receive", base, pairId, secret, "60000")
        val progress = AtomicInteger()
        Transfers.send(relay, keys.encKey, ByteArrayInputStream(data), data.size.toLong(), "file", "IMG_2041.jpg", "image/jpeg",
            { _, _, _ -> progress.incrementAndGet() })
        val got = receiver()
        assertEquals("IMG_2041.jpg", got["name"])
        assertEquals(sha(data), got["sha"])
        assertEquals(2, progress.get())
    }

    @Test fun sendsTextToThePc() {
        val text = "https://example.com/a?b=1 ✓".toByteArray()
        val receiver = Node.start("pc-receive", base, pairId, secret, "30000")
        Transfers.send(relay, keys.encKey, ByteArrayInputStream(text), text.size.toLong(), "text", "shared-link.txt", "text/uri-list",
            { _, _, _ -> })
        val got = receiver()
        assertEquals("text", got["kind"])
        assertEquals("https://example.com/a?b=1 ✓", got["text"])
    }

    @Test fun pauseHoldsAndResumeFinishes() {
        val size = 3 * IslandCrypto.CHUNK + 500
        val sender = Node.start("pc-send", base, pairId, secret, size.toString(), "big.bin", "3000")
        val (item, meta) = inboxMeta()
        val control = TransferControl()
        val done = AtomicInteger()
        val out = ByteArrayOutputStream()
        val error = AtomicReference<Throwable?>()
        val t = thread {
            try {
                Transfers.receive(relay, keys.encKey, item.id, meta, { out.write(it) }, { d, _ ->
                    done.set(d)
                    if (d == 1) control.pause()
                }, control)
            } catch (e: Throwable) { error.set(e) }
        }
        val sent = sender()                      // the PC finished uploading everything
        Thread.sleep(2500)
        assertEquals("paused after part 1", 1, done.get())
        assertTrue(control.paused)
        control.resume()
        t.join(30_000)
        error.get()?.let { throw it }
        assertEquals(4, done.get())
        assertEquals(sent["sha"], sha(out.toByteArray()))
    }

    @Test fun declineStopsAtOnce() {
        val sender = Node.start("pc-send", base, pairId, secret, (2 * IslandCrypto.CHUNK + 10).toString(), "unwanted.zip", "20000")
        val (item, meta) = inboxMeta()
        val control = TransferControl()
        val error = AtomicReference<Throwable?>()
        val got = AtomicInteger()
        val t = thread {
            try {
                Transfers.receive(relay, keys.encKey, item.id, meta, { got.addAndGet(it.size) }, { _, _ -> }, control)
            } catch (e: Throwable) { error.set(e) }
        }
        // Part 1 arrives, then the receiver long-polls for part 2 (held back 20 s by the PC): decline mid-poll.
        val deadline = System.currentTimeMillis() + 10_000
        while (got.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(100)
        Thread.sleep(500)
        val t0 = System.currentTimeMillis()
        control.cancel()
        t.join(5_000)
        assertTrue("stopped within 2 s", System.currentTimeMillis() - t0 < 2_000)
        assertEquals("declined", (error.get() as? TransferError)?.code)
        relay.delete(item.id)
        runCatching { sender() }
    }

    @Test fun resumesFromAPart() {
        val size = 2 * IslandCrypto.CHUNK + 300
        val sent = Node.run("pc-send", base, pairId, secret, size.toString(), "resume.bin")
        val (item, meta) = inboxMeta()
        val first = ByteArrayOutputStream()
        val control = TransferControl()
        runCatching {
            Transfers.receive(relay, keys.encKey, item.id, meta, { first.write(it) }, { d, _ -> if (d == 1) control.cancel() }, control)
        }
        val rest = ByteArrayOutputStream()
        Transfers.receive(relay, keys.encKey, item.id, meta, { rest.write(it) }, { _, _ -> }, null, startPart = 2)
        assertEquals(sent["sha"], sha(first.toByteArray() + rest.toByteArray()))
    }

    @Suppress("unused") private fun unused(r: Response?) = r
}
