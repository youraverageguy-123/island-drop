package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

class CryptoInteropTest {
    private fun sha(b: ByteArray) = IslandCrypto.hex(MessageDigest.getInstance("SHA-256").digest(b))

    @Test fun miniJsonRoundTrip() {
        val text = """{"a":"x\"y\\z\n é","n":12345678901,"f":1.5,"b":true,"z":null,"l":[1,"two",{"k":[]}]}"""
        val v = MiniJson.parse(text).asMap()
        assertEquals("x\"y\\z\n é", v["a"])
        assertEquals(12345678901.0, v["n"])
        assertEquals(true, v["b"])
        assertNull(v["z"])
        assertEquals(3, v["l"].asList().size)
        assertEquals(v, MiniJson.parse(MiniJson.write(v)))
        assertEquals("""{"s":"\u0001"}""".length, MiniJson.write(mapOf("s" to "\u0001")).length)
    }

    @Test fun pairLinks() {
        val ok = IslandCrypto.parsePairLink("https://island-drop.x.workers.dev/p#AAAAAAAAAAAAAAAAAAAAAA.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB")
        assertNotNull(ok)
        assertEquals("https://island-drop.x.workers.dev", ok!!.base)
        assertNull(IslandCrypto.parsePairLink("https://x/p#short.secret"))
        assertNull(IslandCrypto.parsePairLink("javascript:alert(1)//p#AAAAAAAAAAAAAAAAAAAAAA.BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"))
    }

    @Test fun matchesTheWebAppCrypto() {
        Node.assumeAvailable()
        val v = Node.run("vectors")
        val keys = IslandCrypto.derive(v["secret"] as String)
        assertEquals("auth token", v["authToken"], keys.authToken)
        assertEquals("auth hash", v["authHash"], keys.authHash)

        val meta = IslandCrypto.decryptMeta(keys.encKey, v["metaForPhone"] as String, "phone")
        val want = v["metaPhone"].asMap()
        assertEquals(want["name"], meta.name)
        assertEquals(want["noncePrefix"], meta.noncePrefix)
        assertEquals((want["t"] as Double).toLong(), meta.t)
        assertFalse(meta.stale)
        val plain = IslandCrypto.decryptBlock(keys.encKey, meta.prefixBytes, 0, true, IslandCrypto.unb64u(v["block"] as String))
        assertEquals(v["blockSha"], sha(plain))

        // Two blocks: order and the final-block flag are authenticated.
        val two = IslandCrypto.decryptMeta(keys.encKey, v["twoMeta"] as String, "phone")
        val b0 = IslandCrypto.unb64u(v["twoB0"] as String)
        val b1 = IslandCrypto.unb64u(v["twoB1"] as String)
        assertEquals(IslandCrypto.partLength(two.size, 1), b0.size)
        assertEquals(IslandCrypto.partLength(two.size, 2), b1.size)
        val all = IslandCrypto.decryptBlock(keys.encKey, two.prefixBytes, 0, false, b0) +
            IslandCrypto.decryptBlock(keys.encKey, two.prefixBytes, 1, true, b1)
        assertEquals(v["twoSha"], sha(all))
        expectFailure("block 0 marked final") { IslandCrypto.decryptBlock(keys.encKey, two.prefixBytes, 0, true, b0) }
        expectFailure("blocks swapped") { IslandCrypto.decryptBlock(keys.encKey, two.prefixBytes, 0, false, b1) }

        // Direction binding, freshness, old format.
        expectFailure("meta for the PC read as phone") { IslandCrypto.decryptMeta(keys.encKey, v["metaForPc"] as String, "phone") }
        assertTrue(IslandCrypto.decryptMeta(keys.encKey, v["metaForPc"] as String, "pc").kind == "text")
        assertTrue("49 h old meta is stale", IslandCrypto.decryptMeta(keys.encKey, v["staleForPhone"] as String, "phone").stale)
        expectFailure("v1 meta") { IslandCrypto.decryptMeta(keys.encKey, v["v1Meta"] as String, "phone") }
    }

    @Test fun webAppReadsWhatThePhoneWrites() {
        Node.assumeAvailable()
        val v = Node.run("vectors")
        val secret = v["secret"] as String
        val keys = IslandCrypto.derive(secret)
        val meta = IslandCrypto.newMeta("file", "Screenshot 2026 ✓.png", 1234, "image/png")
        val back = Node.run("verify-meta", secret, IslandCrypto.encryptMeta(keys.encKey, meta, "pc"), "pc")
        assertEquals(meta.name, back["name"])
        assertEquals(meta.noncePrefix, back["noncePrefix"])
        assertEquals(2.0, back["v"])
        assertEquals(meta.t.toDouble(), back["t"])
        val data = ByteArray(5000) { (it * 3).toByte() }
        val block = IslandCrypto.encryptBlock(keys.encKey, meta.prefixBytes, 4, true, data)
        val res = Node.run("verify-block", secret, meta.noncePrefix, "4", "1", IslandCrypto.b64u(block))
        assertEquals(sha(data), res["sha"])
    }

    @Test fun signalsMatchTheWebAppAndThePc() {
        Node.assumeAvailable()
        val secret = Node.run("vectors")["secret"] as String
        val keys = IslandCrypto.derive(secret)

        // PC (same format as crypto.js) -> phone.
        val ring = Node.run("signal-enc", secret, "ring", "{}", "phone")["signal"] as String
        val s = IslandCrypto.decryptSignal(keys.encKey, ring, "phone")
        assertEquals("ring", s.kind)
        expectFailure("a signal for the phone read as the pc") { IslandCrypto.decryptSignal(keys.encKey, ring, "pc") }

        // Phone -> PC.
        val status = IslandCrypto.encryptSignal(keys.encKey, "status",
            mapOf("battery" to 64, "charging" to false, "name" to "Galaxy S25 Ultra ✓"), "pc")
        val back = Node.run("signal-dec", secret, status, "pc")
        assertEquals("status", back["kind"])
        assertEquals(64.0, back["battery"])
        assertEquals(false, back["charging"])
        assertEquals("Galaxy S25 Ultra ✓", back["name"])
        assertEquals(1.0, back["v"])

        // Clipboard sync (PC -> phone): the largest text the PC syncs (1,500 UTF-8 bytes) fits one signal
        // under the relay's 2,800-character limit and arrives intact.
        val text = "Grüße · ".repeat(150).toByteArray(Charsets.UTF_8).copyOf(1497).toString(Charsets.UTF_8).trimEnd('�') + "end"
        assertTrue(text.toByteArray(Charsets.UTF_8).size <= 1500)
        // (Encrypted here in the PC's format, read back by crypto.js: only base64url crosses the command line.)
        val clip = IslandCrypto.encryptSignal(keys.encKey, "clipboard", mapOf("text" to text), "phone")
        assertTrue("clipboard signal is ${clip.length} chars", clip.length <= 2800)
        val c = Node.run("signal-dec", secret, clip, "phone")
        assertEquals("clipboard", c["kind"])
        assertEquals(text, c["text"])
        assertEquals(text, IslandCrypto.decryptSignal(keys.encKey, clip, "phone").body["text"])
    }

    @Test fun signalsRejectHostileInput() {
        val keys = IslandCrypto.derive(IslandCrypto.b64u(IslandCrypto.randomBytes(32)))
        val now = System.currentTimeMillis()
        val ok = IslandCrypto.encryptSignal(keys.encKey, "ring", emptyMap(), "phone", now)
        assertEquals("ring", IslandCrypto.decryptSignal(keys.encKey, ok, "phone", now + 60_000).kind)
        expectFailure("3 min old") { IslandCrypto.decryptSignal(keys.encKey, ok, "phone", now + 180_000) }
        expectFailure("3 min ahead") { IslandCrypto.decryptSignal(keys.encKey, ok, "phone", now - 180_000) }
        expectFailure("overlong kind") {
            IslandCrypto.decryptSignal(keys.encKey, IslandCrypto.encryptSignal(keys.encKey, "x".repeat(40), emptyMap(), "phone"), "phone")
        }
        expectFailure("oversized") { IslandCrypto.decryptSignal(keys.encKey, "A".repeat(5000), "phone") }
        val raw = IslandCrypto.unb64u(ok).also { it[20] = (it[20].toInt() xor 1).toByte() }
        expectFailure("tampered") { IslandCrypto.decryptSignal(keys.encKey, IslandCrypto.b64u(raw), "phone") }
        val other = IslandCrypto.derive(IslandCrypto.b64u(IslandCrypto.randomBytes(32)))
        expectFailure("another pair's key") { IslandCrypto.decryptSignal(other.encKey, ok, "phone") }

        val seen = SignalSeen()
        val id = IslandCrypto.decryptSignal(keys.encKey, ok, "phone").n
        assertTrue(seen.add(id, now))
        assertFalse("a replay within 5 min", seen.add(id, now + 60_000))
        assertTrue("forgotten after 5 min", seen.add(id, now + 6 * 60_000))
    }

    @Test fun seenListKeepsEntriesPastAFutureT() {
        val f = kotlin.io.path.createTempFile("seen", ".txt").toFile()
        val s = SeenList(f)
        val now = System.currentTimeMillis()
        val h = 3600_000L
        s.add("future", now + 5 * h, now)
        s.add("plain", 0, now)
        assertTrue(SeenList(f).has("future", now + 49 * h))
        assertFalse(SeenList(f).has("plain", now + 49 * h))
        f.delete()
    }

    private fun expectFailure(what: String, block: () -> Unit) {
        try {
            block()
            fail("$what should have failed")
        } catch (e: AssertionError) {
            throw e
        } catch (e: Exception) {
            // expected
        }
    }
}
