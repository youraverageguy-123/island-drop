package app.islanddrop.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** The relay is untrusted, and names from the PC are only suggestions: hostile inputs must fail cleanly. */
class HostileInputTest {
    // ── MiniJson ──────────────────────────────────────────────────────────────
    @Test fun deepNestingIsRefusedNotAStackOverflow() {
        for (open in listOf("[", "{\"a\":")) {
            val text = open.repeat(100_000)
            try {
                MiniJson.parse(text)
                fail("parsed $open nesting")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("nested"))
            }
        }
        // Up to the limit still works.
        val ok = "[".repeat(MiniJson.MAX_DEPTH) + "]".repeat(MiniJson.MAX_DEPTH)
        assertTrue(MiniJson.parse(ok) is List<*>)
        try { MiniJson.parse("[".repeat(MiniJson.MAX_DEPTH + 1) + "]".repeat(MiniJson.MAX_DEPTH + 1)); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun malformedJsonThrowsIllegalArgument() {
        val bad = listOf("", "{", "[1,", "{\"a\"}", "{\"a\":1,}", "\"abc", "\"\\u12\"", "\"\\uzzzz\"", "tru", "nul", "-", "1e",
            "{} x", "[1 2]", "{1:2}", "\u0000")
        for (text in bad) {
            try { MiniJson.parse(text); fail("parsed: $text") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun hugeNumbersDontBreakAnything() {
        val m = MiniJson.parse("{\"size\":1e999,\"parts\":-1e999,\"n\":${"9".repeat(5000)}}").asMap()
        assertEquals(Double.POSITIVE_INFINITY, m["size"] as Double, 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, m["parts"] as Double, 0.0)
        assertTrue((m["n"] as Double) > 1e300)
    }

    // ── SafeName ──────────────────────────────────────────────────────────────
    @Test fun safeNameStripsPathsAndHiddenNames() {
        assertEquals("_.._.._etc_passwd", SafeName.of("/../../etc/passwd").let { it })
        assertFalse(SafeName.of("../../x").contains('/'))
        assertEquals("file", SafeName.of(".."))
        assertEquals("file", SafeName.of("..."))
        assertEquals("bashrc", SafeName.of(".bashrc"))
        assertEquals("file", SafeName.of("   "))
        assertEquals("file", SafeName.of("CON.txt"))
        assertEquals("a_b_c_d", SafeName.of("a\\b:c|d"))
        assertEquals("name", SafeName.of("name. . "))
    }

    @Test fun safeNameRemovesControlAndFormatCharacters() {
        // RLO extension spoof, zero-width space, BOM, word joiner, Arabic letter mark, C1 control, line separator.
        val out = SafeName.of("invoice\u202Efdp.exe\u200B\uFEFF\u2060\u061C\u0085\u2028x")
        for (ch in out) {
            val t = Character.getType(ch)
            assertTrue("kept U+%04X".format(ch.code), t != Character.FORMAT.toInt() && t != Character.CONTROL.toInt() &&
                t != Character.LINE_SEPARATOR.toInt())
        }
        assertTrue(out.startsWith("invoice_fdp.exe"))
        assertEquals("a_b", SafeName.of("a\uD800b"))           // lone surrogate
        assertEquals("a\uD83D\uDE00b.jpg", SafeName.of("a\uD83D\uDE00b.jpg"))   // emoji kept whole
    }

    @Test fun safeNameFitsFilesystemLimitsInBytes() {
        val cjk = "漢".repeat(200) + ".jpeg"
        val out = SafeName.of(cjk)
        assertTrue(out.endsWith(".jpeg"))
        assertTrue(out.toByteArray(Charsets.UTF_8).size <= SafeName.MAX_UTF8_BYTES)
        val emoji = "\uD83D\uDE00".repeat(100) + ".png"
        val e = SafeName.of(emoji)
        assertTrue(e.endsWith(".png"))
        assertTrue(e.toByteArray(Charsets.UTF_8).size <= SafeName.MAX_UTF8_BYTES)
        for (i in e.indices) if (Character.isHighSurrogate(e[i])) assertTrue(Character.isLowSurrogate(e[i + 1]))
        assertFalse(e.any { it == '\uFFFD' })
        assertEquals(120, SafeName.of("a".repeat(500)).length)
    }

    // ── Relay against a hostile server ────────────────────────────────────────
    private var server: ServerSocket? = null

    /** A one-shot HTTP server answering every request with `respond()` (raw bytes after the headers). */
    private fun serve(status: Int, body: ByteArray, contentLength: Long? = body.size.toLong(), contentType: String = "application/octet-stream"): String {
        val s = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        server = s
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    c.use { sock ->
                        val input = sock.getInputStream()
                        // Read the request head.
                        var last4 = 0
                        while (true) {
                            val b = input.read()
                            if (b < 0) return@use
                            last4 = (last4 shl 8) or b
                            if (last4 == 0x0d0a0d0a) break
                        }
                        val head = StringBuilder("HTTP/1.1 $status X\r\nContent-Type: $contentType\r\nConnection: close\r\n")
                        if (contentLength != null) head.append("Content-Length: $contentLength\r\n")
                        head.append("\r\n")
                        runCatching {
                            sock.getOutputStream().write(head.toString().toByteArray())
                            sock.getOutputStream().write(body)
                            sock.getOutputStream().flush()
                        }
                    }
                }
            }
        }
        return "http://127.0.0.1:${s.localPort}"
    }

    @After fun stop() { server?.close() }

    private val id = "12345678-1234-1234-1234-123456789abc"

    @Test fun getPartAcceptsExactLength() {
        val relay = Relay(serve(200, ByteArray(100) { it.toByte() }), "p", "t")
        val part = relay.getPart(id, 1, 0, 100)
        assertEquals(200, part.status)
        assertEquals(100, part.body!!.size)
    }

    @Test fun getPartRefusesShortAndLongBodies() {
        for ((sent, declared) in listOf(99 to 99L, 101 to 101L, 5000 to null)) {
            val relay = Relay(serve(200, ByteArray(sent), declared), "p", "t")
            try {
                relay.getPart(id, 1, 0, 100)
                fail("accepted $sent bytes")
            } catch (e: RelayError) {
                assertEquals(502, e.status)
            }
            stop()
        }
    }

    @Test fun getPartPassesStatusesWithoutBody() {
        val relay = Relay(serve(204, ByteArray(0)), "p", "t")
        val part = relay.getPart(id, 1, 0, 100)
        assertEquals(204, part.status)
        assertNull(part.body)
    }

    @Test fun inboxRefusesHugeAndDeepResponses() {
        val huge = ByteArray(Relay.MAX_JSON_BYTES + 10) { ' '.code.toByte() }
        for (declared in listOf(huge.size.toLong(), null)) {
            try {
                Relay(serve(200, huge, declared, "application/json"), "p", "t").inbox("phone")
                fail("accepted a huge inbox")
            } catch (e: RelayError) {
                assertEquals(502, e.status)
            }
            stop()
        }
        val deep = ("{\"items\":" + "[".repeat(200_000)).toByteArray()
        try {
            Relay(serve(200, deep, deep.size.toLong(), "application/json"), "p", "t").inbox("phone")
            fail("accepted deep nesting")
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun inboxDropsItemsWithIdsThatArentUuids() {
        val json = """{"items":[{"id":"../../x","meta":"m"},{"id":"$id","meta":"m","size":1e999,"parts":"x"},{"id":5,"meta":"m"}]}"""
        val items = Relay(serve(200, json.toByteArray(), contentType = "application/json"), "p", "t").inbox("phone")
        assertEquals(listOf(id), items.map { it.id })
    }
}
