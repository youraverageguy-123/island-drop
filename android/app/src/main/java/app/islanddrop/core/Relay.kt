package app.islanddrop.core

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

class RelayError(val status: Int, message: String) : IOException(message)

data class InboxItem(val id: String, val meta: String, val size: Long, val parts: Int, val received: Int, val created: Long)

/** HTTP + WebSocket client for one pair on the relay (PROTOCOL.md "HTTP API"). Thread-safe. */
class Relay(base: String, val pairId: String, private val token: String, client: OkHttpClient? = null) {
    val base = base.trimEnd('/')
    // Long-polls hold a request for up to 25 s on the relay; parts are 8 MiB.
    val http: OkHttpClient = client ?: OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    companion object {
        val MSG_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        /** Largest JSON answer accepted (an inbox of a few thousand items fits easily). */
        const val MAX_JSON_BYTES = 4 * 1024 * 1024
        private val JSON = "application/json".toMediaType()
        private val BYTES = "application/octet-stream".toMediaType()

        fun register(base: String, pairId: String, authHash: String, client: OkHttpClient = OkHttpClient()): Int {
            val body = MiniJson.write(mapOf("pairId" to pairId, "authHash" to authHash)).toRequestBody(JSON)
            client.newCall(Request.Builder().url("${base.trimEnd('/')}/api/register").post(body).build()).execute().use {
                return it.code
            }
        }
    }

    private fun url(path: String) = "$base/api/p/$pairId$path"

    /** A JSON response body, refused above `max` bytes (the relay is untrusted: no unbounded reads). */
    private fun jsonBody(res: Response, max: Int = MAX_JSON_BYTES): String {
        val body = res.body ?: throw RelayError(502, "empty response")
        if (body.contentLength() > max) throw RelayError(502, "response too large")
        val bytes = body.byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                if (out.size() + r > max) throw RelayError(502, "response too large")
                out.write(buf, 0, r)
            }
            out.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun req(path: String) = Request.Builder().url(url(path)).header("Authorization", "Bearer $token")
        .header("Cache-Control", "no-store")

    private fun check(code: Int, what: String) {
        if (code == 401) throw RelayError(401, "This phone is no longer paired")
        if (code !in 200..299) throw RelayError(code, "$what: relay said $code")
    }

    fun inbox(role: String): List<InboxItem> {
        http.newCall(req("/inbox?for=$role").get().build()).execute().use { res ->
            check(res.code, "inbox")
            val items = MiniJson.parse(jsonBody(res)).asMap()["items"].asList()
            return items.mapNotNull { raw ->
                val m = raw.asMap()
                val id = m["id"] as? String ?: return@mapNotNull null
                val meta = m["meta"] as? String ?: return@mapNotNull null
                // The relay is untrusted: ids go into URL paths, so accept only UUIDs.
                if (!MSG_ID.matches(id)) return@mapNotNull null
                InboxItem(id, meta, (m["size"] as? Double)?.toLong() ?: 0, (m["parts"] as? Double)?.toInt() ?: 0,
                    (m["received"] as? Double)?.toInt() ?: 0, (m["created"] as? Double)?.toLong() ?: 0)
            }
        }
    }

    /** Creates a message; returns its id. */
    fun send(to: String, meta: String, cipherSize: Long): String {
        val body = MiniJson.write(mapOf("meta" to meta, "size" to cipherSize)).toRequestBody(JSON)
        http.newCall(req("/send?to=$to").post(body).build()).execute().use { res ->
            if (res.code == 413) throw RelayError(413, "Too big for the relay")
            if (res.code == 429) throw RelayError(429, "Too many files waiting on the relay")
            check(res.code, "send")
            val id = MiniJson.parse(jsonBody(res, 64 * 1024)).asMap()["msgId"] as? String
            if (id == null || !MSG_ID.matches(id)) throw RelayError(500, "bad message id")
            return id
        }
    }

    /** Uploads part n. Returns the HTTP status (429 = relay buffer full, retry; 404 = cancelled). */
    fun putPart(id: String, n: Int, bytes: ByteArray, track: ((Call) -> Unit)? = null): Int {
        val call = http.newCall(req("/part/$id?n=$n").put(bytes.toRequestBody(BYTES)).build())
        track?.invoke(call)
        call.execute().use { return it.code }
    }

    class Part(val status: Int, val body: ByteArray?)

    /** Long-polls part n (the relay waits up to 25 s). ack = parts we're done with (0 = none). */
    fun getPart(id: String, n: Int, ack: Int, expectedLength: Int, track: ((Call) -> Unit)? = null): Part {
        val q = "/part/$id?n=$n&wait=1" + if (ack > 0) "&ack=$ack" else ""
        val call = http.newCall(req(q).get().build())
        track?.invoke(call)
        call.execute().use { res ->
            if (res.code != 200) return Part(res.code, null)
            // Read exactly the length the encrypted meta implies; anything else is an error.
            val body = res.body!!.byteStream().use { input ->
                val buf = ByteArray(expectedLength)
                var off = 0
                while (off < expectedLength) {
                    val r = input.read(buf, off, expectedLength - off)
                    if (r < 0) break
                    off += r
                }
                if (off != expectedLength || input.read() != -1) throw RelayError(502, "wrong part length")
                buf
            }
            return Part(200, body)
        }
    }

    fun delete(id: String) {
        if (!MSG_ID.matches(id)) return
        runCatching { http.newCall(req("/file/$id").delete().build()).execute().close() }
    }

    fun hello() {
        runCatching { http.newCall(req("/hello?from=phone").post(ByteArray(0).toRequestBody(null)).build()).execute().close() }
    }

    fun unpair() {
        runCatching { http.newCall(req("").delete().build()).execute().close() }
    }

    /** The phone role's WebSocket ({"type":"new","id":…} pushes). Keepalive: send "ping", get "pong". */
    fun websocket(listener: WebSocketListener): WebSocket {
        val wsBase = base.replaceFirst(Regex("^http"), "ws")
        val request = Request.Builder().url("$wsBase/api/p/$pairId/ws?for=phone")
            .header("Authorization", "Bearer $token").build()
        return http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build().newWebSocket(request, listener)
    }
}
