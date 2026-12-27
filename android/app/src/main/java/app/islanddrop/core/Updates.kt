package app.islanddrop.core

import java.io.InputStream
import java.security.MessageDigest

/**
 * Self-update from the project's GitHub releases. Plain Kotlin so it runs in JVM unit tests.
 *
 * Trust: the release JSON comes from api.github.com over HTTPS, but it is still parsed as untrusted input.
 * An update is offered only for a newer plain version with an `Island.apk` asset at the expected download
 * URL and a SHA-256 digest; the downloaded file must match that size and digest before it is handed to
 * Android's installer, which in turn refuses an APK not signed with the installed app's key.
 */
object Updates {
    const val REPO = "youraverageguy-123/island-drop"
    const val API = "https://api.github.com/repos/$REPO/releases/latest"
    /**
     * A small file attached to every release (written by tools/sign-release.ps1), served by GitHub's download
     * servers: unlike the API (60 requests an hour per internet address, often shared by a whole mobile network),
     * it isn't rate-limited. The API is the fallback for releases without one.
     */
    const val MANIFEST = "https://github.com/$REPO/releases/latest/download/update.json"
    const val MANIFEST_NAME = "update.json"
    const val DOWNLOAD_PREFIX = "https://github.com/$REPO/releases/download/"
    const val ASSET = "Island.apk"
    const val MAX_APK_BYTES = 100L * 1024 * 1024
    const val MAX_JSON_BYTES = 512 * 1024

    /** `news`: what is new, in a few short plain lines (written by whoever made the release: untrusted text). */
    data class Release(val version: String, val url: String, val size: Long, val sha256: String, val news: List<String> = emptyList())

    const val MOST_NEWS = 5
    private const val LONGEST_NEWS = 110

    /** One line of plain text: no control or direction-changing characters, no Markdown, not too long. */
    private fun plain(line: String): String {
        val t = line.filter { !it.isISOControl() && it.category != CharCategory.FORMAT && it.category != CharCategory.SURROGATE }
            .replace("**", "").replace("`", "").replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1").trim()
        return if (t.length <= LONGEST_NEWS) t else t.take(LONGEST_NEWS - 1).trimEnd() + "\u2026"
    }

    private fun news(lines: List<String>) = lines.map(::plain).filter { it.isNotEmpty() }.take(MOST_NEWS)

    /** "v1.1.0" or "1.1" → [1, 1, 0] / [1, 1]; null for anything else (pre-release tags such as 1.2-beta too). */
    fun parseVersion(v: String): List<Int>? {
        val t = v.trim().removePrefix("v").removePrefix("V")
        if (t.isEmpty() || t.length > 24) return null
        val parts = t.split('.')
        if (parts.size > 4) return null
        return parts.map { p ->
            if (p.isEmpty() || p.length > 6 || !p.all { it in '0'..'9' }) return null
            p.toInt()
        }
    }

    /** True only if `candidate` is a strictly higher version than `installed` (never a downgrade). */
    fun isNewer(candidate: String, installed: String): Boolean {
        val a = parseVersion(candidate) ?: return false
        val b = parseVersion(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The release in a `/releases/latest` response, or null if it isn't one this app can install. */
    fun parseRelease(json: String): Release? {
        if (json.length > MAX_JSON_BYTES) return null
        val m = runCatching { MiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return null
        if (m["draft"] == true || m["prerelease"] == true) return null
        val tag = m["tag_name"] as? String ?: return null
        val version = parseVersion(tag) ?: return null
        val assets = m["assets"] as? List<*> ?: return null
        val apk = assets.mapNotNull { it as? Map<*, *> }.singleOrNull { it["name"] == ASSET } ?: return null
        // The URL is rebuilt from the checked tag rather than trusted: only GitHub's own download address.
        val url = apk["browser_download_url"] as? String ?: return null
        if (url != "$DOWNLOAD_PREFIX$tag/$ASSET") return null
        val size = (apk["size"] as? Double)?.takeIf { it == Math.floor(it) }?.toLong() ?: return null
        if (size <= 0 || size > MAX_APK_BYTES) return null
        val digest = (apk["digest"] as? String) ?: return null
        if (!digest.startsWith("sha256:")) return null
        val hex = digest.removePrefix("sha256:").lowercase()
        if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
        // The release page's text: only its list, not the paragraphs around it.
        val list = (m["body"] as? String ?: "").take(4000).lines().map { it.trim() }.filter { it.startsWith("- ") || it.startsWith("* ") }.map { it.drop(2) }
        return Release(version.joinToString("."), url, size, hex, news(list))
    }

    /**
     * The release described by update.json: {"version": "1.2.2", "size": 3346601, "sha256": "<64 hex>"}, with an
     * optional "news": ["What is new, one line each"]. The APK's
     * address is built from the checked version (never read from the file), the same one the API check accepts.
     */
    fun parseManifest(json: String): Release? {
        if (json.length > 4096) return null
        val m = runCatching { MiniJson.parse(json) as? Map<*, *> }.getOrNull() ?: return null
        val version = parseVersion(m["version"] as? String ?: return null) ?: return null
        val size = (m["size"] as? Double)?.takeIf { it == Math.floor(it) }?.toLong() ?: return null
        if (size <= 0 || size > MAX_APK_BYTES) return null
        val hex = (m["sha256"] as? String)?.lowercase() ?: return null
        if (hex.length != 64 || !hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
        val v = version.joinToString(".")
        return Release(v, "${DOWNLOAD_PREFIX}v$v/$ASSET", size, hex, news((m["news"] as? List<*>).orEmpty().take(20).mapNotNull { it as? String }))
    }

    /** What parseManifest reads back: a found update is kept in the settings until it is installed. */
    fun writeManifest(r: Release): String =
        MiniJson.write(mapOf("version" to r.version, "size" to r.size, "sha256" to r.sha256, "news" to r.news))

    enum class Tell { Nothing, Line, Sheet }

    /** What the open app shows about `found`: the sheet once per version, then a line until that is closed too. */
    fun tell(found: Release?, installed: String, asked: String?, closed: String?): Tell = when {
        found == null || !isNewer(found.version, installed) || closed == found.version -> Tell.Nothing
        asked == found.version -> Tell.Line
        else -> Tell.Sheet
    }

    /**
     * Copies at most `expectedSize` bytes from `input` to `write`, hashing as it goes. Returns the SHA-256 in hex,
     * or null if the stream was longer or shorter than expected.
     */
    fun copyAndHash(input: InputStream, expectedSize: Long, write: (ByteArray, Int) -> Unit,
                    progress: (Long) -> Unit = {}): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            total += r
            if (total > expectedSize) return null
            md.update(buf, 0, r)
            write(buf, r)
            progress(total)
        }
        if (total != expectedSize) return null
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Constant-time compare of two hex digests. */
    fun sameDigest(a: String, b: String): Boolean =
        a.length == b.length && MessageDigest.isEqual(a.lowercase().toByteArray(), b.lowercase().toByteArray())
}
