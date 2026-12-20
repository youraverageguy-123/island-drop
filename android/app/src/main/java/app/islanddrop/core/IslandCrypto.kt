package app.islanddrop.core

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// The Island Drop wire crypto (PROTOCOL.md), identical to relay/public/crypto.js and the PC mod.
object IslandCrypto {
    const val CHUNK = 8 * 1024 * 1024
    const val TAG = 16
    const val META_MAX_AGE_MS = 48L * 3600 * 1000
    const val META_MAX_SKEW_MS = 6L * 3600 * 1000
    private val random = SecureRandom()

    fun b64u(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun unb64u(text: String): ByteArray =
        Base64.getUrlDecoder().decode(text.replace('+', '-').replace('/', '_').trimEnd('='))

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun hmac(key: ByteArray, label: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(label.toByteArray(Charsets.UTF_8))
    }

    /** Keys derived from the 32-byte pairing secret (b64url). */
    class Keys(val authToken: String, val authHash: String, val encKey: ByteArray, val lanKey: ByteArray)

    fun derive(secret: String): Keys {
        val raw = unb64u(secret)
        require(raw.size == 32) { "bad secret" }
        val token = b64u(hmac(raw, "island-auth-v1"))
        val hash = hex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))
        return Keys(token, hash, hmac(raw, "island-enc-v1"), hmac(raw, "island-lan-v1"))
    }

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray, data: ByteArray, off: Int = 0,
                    len: Int = data.size): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return c.doFinal(data, off, len)
    }

    private fun metaAad(to: String): ByteArray {
        require(to == "pc" || to == "phone") { "bad role" }
        return "island-meta-v2:$to".toByteArray(Charsets.US_ASCII)
    }

    /** Message metadata (PROTOCOL.md "Metadata"). `stale` is set by decryptMeta, never sent. */
    data class Meta(
        val kind: String,
        val name: String,
        val size: Long,
        val mime: String,
        val noncePrefix: String,
        val t: Long,
        val stale: Boolean = false,
    ) {
        val prefixBytes: ByteArray get() = unb64u(noncePrefix)
    }

    fun newMeta(kind: String, name: String, size: Long, mime: String): Meta =
        Meta(kind, name, size, mime.ifEmpty { "application/octet-stream" }, b64u(randomBytes(8)), System.currentTimeMillis())

    /** to = the receiving role. */
    fun encryptMeta(encKey: ByteArray, meta: Meta, to: String): String {
        val json = MiniJson.write(linkedMapOf(
            "v" to 2, "kind" to meta.kind, "name" to meta.name, "size" to meta.size, "mime" to meta.mime,
            "noncePrefix" to meta.noncePrefix, "chunk" to CHUNK, "t" to meta.t,
        ))
        val iv = randomBytes(12)
        return b64u(iv + gcm(Cipher.ENCRYPT_MODE, encKey, iv, metaAad(to), json.toByteArray(Charsets.UTF_8)))
    }

    /** to = our own role. Throws if it isn't for us or is malformed. */
    fun decryptMeta(encKey: ByteArray, text: String, to: String, now: Long = System.currentTimeMillis()): Meta {
        val raw = unb64u(text)
        require(raw.size > 12 + TAG) { "short meta" }
        val plain = gcm(Cipher.DECRYPT_MODE, encKey, raw.copyOfRange(0, 12), metaAad(to), raw, 12, raw.size - 12)
        val m = MiniJson.parse(String(plain, Charsets.UTF_8)).asMap()
        val v = m["v"] as? Double
        val chunk = m["chunk"] as? Double
        val size = m["size"] as? Double
        val t = m["t"] as? Double
        val prefix = m["noncePrefix"] as? String
        require(v == 2.0 && chunk == CHUNK.toDouble()) { "unsupported metadata" }
        require(size != null && size >= 0 && size == Math.floor(size) && size <= 9.007e15) { "bad size" }
        require(t != null && t == Math.floor(t) && Math.abs(t) <= 9.007e15) { "bad t" }
        require(prefix != null && runCatching { unb64u(prefix).size == 8 }.getOrDefault(false)) { "bad nonce prefix" }
        val tl = t.toLong()
        return Meta(
            kind = if (m["kind"] == "text") "text" else "file",
            name = m["name"] as? String ?: "file",
            size = size.toLong(),
            mime = m["mime"] as? String ?: "application/octet-stream",
            noncePrefix = prefix,
            t = tl,
            stale = tl < now - META_MAX_AGE_MS || tl > now + META_MAX_SKEW_MS,
        )
    }

    // ── signals (PROTOCOL.md "Signals") ──────────────────────────────────────
    const val SIGNAL_MAX_SKEW_MS = 120_000L
    private val SIGNAL_ID = Regex("^[A-Za-z0-9_-]{16}$")

    private fun signalAad(to: String): ByteArray {
        require(to == "pc" || to == "phone") { "bad role" }
        return "island-signal-v1:$to".toByteArray(Charsets.US_ASCII)
    }

    /** A decrypted signal: `n` is its id for the replay check, `body` holds every field. */
    class Signal(val kind: String, val t: Long, val n: String, val body: Map<String, Any?>)

    /** to = the receiving role. fields = extra members, e.g. mapOf("battery" to 80). */
    fun encryptSignal(encKey: ByteArray, kind: String, fields: Map<String, Any?>, to: String,
                      now: Long = System.currentTimeMillis()): String {
        val body = LinkedHashMap<String, Any?>(fields)
        body["v"] = 1
        body["kind"] = kind
        body["t"] = now
        body["n"] = b64u(randomBytes(12))
        val iv = randomBytes(12)
        return b64u(iv + gcm(Cipher.ENCRYPT_MODE, encKey, iv, signalAad(to), MiniJson.write(body).toByteArray(Charsets.UTF_8)))
    }

    /** to = our own role. Throws if it isn't for us, is malformed or is more than 2 min off our clock. */
    fun decryptSignal(encKey: ByteArray, text: String, to: String, now: Long = System.currentTimeMillis()): Signal {
        require(text.length <= 4096) { "signal too long" }
        val raw = unb64u(text)
        require(raw.size > 12 + TAG) { "short signal" }
        val plain = gcm(Cipher.DECRYPT_MODE, encKey, raw.copyOfRange(0, 12), signalAad(to), raw, 12, raw.size - 12)
        val m = MiniJson.parse(String(plain, Charsets.UTF_8)).asMap()
        val kind = m["kind"] as? String
        val t = m["t"] as? Double
        val n = m["n"] as? String
        require(m["v"] == 1.0 && kind != null && kind.isNotEmpty() && kind.length <= 32) { "unsupported signal" }
        require(t != null && t == Math.floor(t) && Math.abs(t) <= 9.007e15) { "bad t" }
        require(n != null && SIGNAL_ID.matches(n)) { "bad id" }
        require(Math.abs(t.toLong() - now) <= SIGNAL_MAX_SKEW_MS) { "stale signal" }
        return Signal(kind, t.toLong(), n, m)
    }

    fun blockCount(size: Long): Int = maxOf(1L, (size + CHUNK - 1) / CHUNK).toInt()

    fun cipherSize(size: Long): Long = size + blockCount(size).toLong() * TAG

    /** Exact ciphertext length of part n (1-based). */
    fun partLength(size: Long, n: Int): Int {
        val parts = blockCount(size)
        return if (n < parts) CHUNK + TAG else (size - (parts - 1).toLong() * CHUNK + TAG).toInt()
    }

    private fun blockNonce(prefix: ByteArray, index: Int): ByteArray =
        ByteBuffer.allocate(12).put(prefix).putInt(index).array()

    private val aadLast = byteArrayOf(1)
    private val aadMid = byteArrayOf(0)

    fun encryptBlock(encKey: ByteArray, prefix: ByteArray, index: Int, last: Boolean, plain: ByteArray, len: Int = plain.size): ByteArray =
        gcm(Cipher.ENCRYPT_MODE, encKey, blockNonce(prefix, index), if (last) aadLast else aadMid, plain, 0, len)

    fun decryptBlock(encKey: ByteArray, prefix: ByteArray, index: Int, last: Boolean, cipher: ByteArray): ByteArray =
        gcm(Cipher.DECRYPT_MODE, encKey, blockNonce(prefix, index), if (last) aadLast else aadMid, cipher)

    /** A pairing link or QR text: island://p#<pairId>.<secret> (same Wi-Fi only, base "") or https://host/p#… (a relay too). */
    data class PairLink(val base: String, val pairId: String, val secret: String)

    fun parsePairLink(text: String): PairLink? {
        val m = Regex("""^(?:island:/|(https?://[^/#?\s]+))/p#([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})\s*$""").find(text.trim()) ?: return null
        return PairLink(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }
}

/** Signal ids seen in the last 5 minutes, so a relay can't replay a signal. Memory only. Thread-safe. */
class SignalSeen {
    private val entries = LinkedHashMap<String, Long>()

    /** True if `id` is new (and remembers it), false for a replay. */
    @Synchronized
    fun add(id: String, now: Long = System.currentTimeMillis()): Boolean {
        entries.entries.removeIf { it.value < now - 5 * 60_000L }
        if (id in entries) return false
        if (entries.size >= 512) entries.remove(entries.keys.first())
        entries[id] = now
        return true
    }
}
