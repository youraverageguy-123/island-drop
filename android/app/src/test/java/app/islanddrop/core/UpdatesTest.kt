package app.islanddrop.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class UpdatesTest {
    private val goodDigest = "2d73bdaba7da7f6fc9451fb388dfb3f8729d56dd3c7c6757fd9efe328e0187da"

    // The shape of GitHub's /releases/latest answer (trimmed to the fields Island reads, plus some it ignores).
    private fun release(
        tag: String = "v1.1.0",
        url: String = "https://github.com/youraverageguy-123/island-drop/releases/download/$tag/Island.apk",
        name: String = "Island.apk",
        size: String = "7058033",
        digest: String? = "sha256:$goodDigest",
        extra: String = "",
    ) = """{"url":"https://api.github.com/repos/youraverageguy-123/island-drop/releases/1","tag_name":"$tag",
        "name":"Island $tag","draft":false,"prerelease":false,"body":"Notes",$extra
        "author":{"login":"someone","id":1},
        "assets":[{"name":"$name","content_type":"application/vnd.android.package-archive","size":$size,
        ${if (digest == null) "" else "\"digest\":\"$digest\","}"browser_download_url":"$url"}]}"""

    @Test fun versions() {
        assertTrue(Updates.isNewer("v1.1.0", "1.0"))
        assertTrue(Updates.isNewer("1.0.1", "1.0"))
        assertTrue(Updates.isNewer("2", "1.9.9"))
        assertTrue(Updates.isNewer("1.10", "1.9"))
        assertFalse(Updates.isNewer("1.0", "1.0.0"))
        assertFalse(Updates.isNewer("v1.0.0", "1.1.0"))   // never a downgrade
        assertFalse(Updates.isNewer("1.2-beta", "1.0"))   // pre-release tags aren't offered
        assertFalse(Updates.isNewer("", "1.0"))
        assertFalse(Updates.isNewer("1..2", "1.0"))
        assertFalse(Updates.isNewer("99999999", "1.0"))   // absurd numbers are not a version
        assertFalse(Updates.isNewer("1.1.0", "garbage"))
    }

    @Test fun parsesGitHubRelease() {
        val r = Updates.parseRelease(release())
        assertNotNull(r)
        r!!
        assertEquals("1.1.0", r.version)
        assertEquals(7058033L, r.size)
        assertEquals(goodDigest, r.sha256)
        assertEquals("https://github.com/youraverageguy-123/island-drop/releases/download/v1.1.0/Island.apk", r.url)
    }

    @Test fun refusesReleasesItCannotTrust() {
        assertNull("other host", Updates.parseRelease(release(url = "https://evil.example/Island.apk")))
        assertNull("other repo", Updates.parseRelease(release(url = "https://github.com/someone/island-drop/releases/download/v1.1.0/Island.apk")))
        assertNull("http", Updates.parseRelease(release(url = "http://github.com/youraverageguy-123/island-drop/releases/download/v1.1.0/Island.apk")))
        assertNull("url for another tag", Updates.parseRelease(release(url = "https://github.com/youraverageguy-123/island-drop/releases/download/v9.9.9/Island.apk")))
        assertNull("no digest", Updates.parseRelease(release(digest = null)))
        assertNull("md5 digest", Updates.parseRelease(release(digest = "md5:0123456789abcdef0123456789abcdef")))
        assertNull("short digest", Updates.parseRelease(release(digest = "sha256:abcd")))
        assertNull("other asset", Updates.parseRelease(release(name = "Other.apk")))
        assertNull("too big", Updates.parseRelease(release(size = "${200L * 1024 * 1024}")))
        assertNull("zero size", Updates.parseRelease(release(size = "0")))
        assertNull("fractional size", Updates.parseRelease(release(size = "1.5")))
        assertNull("odd tag", Updates.parseRelease(release(tag = "v1.1.0/../x")))
        assertNull("pre-release", Updates.parseRelease(release().replace("\"prerelease\":false", "\"prerelease\":true")))
        assertNull("not json", Updates.parseRelease("<html>"))
        assertNull("deep nesting", Updates.parseRelease("[".repeat(5000)))
        assertNull("not an object", Updates.parseRelease("[1,2]"))
    }

    @Test fun readsTheUpdateManifest() {
        val r = Updates.parseManifest("""{"version":"1.2.2","size":3346601,"sha256":"${goodDigest.uppercase()}"}""")
        assertNotNull(r)
        assertEquals("1.2.2", r!!.version)
        assertEquals(3346601L, r.size)
        assertEquals(goodDigest, r.sha256)
        // The download address is built from the checked version, never taken from the file.
        assertEquals("https://github.com/youraverageguy-123/island-drop/releases/download/v1.2.2/Island.apk", r.url)
        val withUrl = Updates.parseManifest("""{"version":"1.2.2","size":1,"sha256":"$goodDigest","url":"https://evil.example/x.apk"}""")
        assertEquals("https://github.com/youraverageguy-123/island-drop/releases/download/v1.2.2/Island.apk", withUrl!!.url)
    }

    @Test fun refusesBadManifests() {
        assertNull("odd version", Updates.parseManifest("""{"version":"1.2.2/../x","size":1,"sha256":"$goodDigest"}"""))
        assertNull("pre-release", Updates.parseManifest("""{"version":"1.3-beta","size":1,"sha256":"$goodDigest"}"""))
        assertNull("no digest", Updates.parseManifest("""{"version":"1.2.2","size":1}"""))
        assertNull("short digest", Updates.parseManifest("""{"version":"1.2.2","size":1,"sha256":"abcd"}"""))
        assertNull("zero size", Updates.parseManifest("""{"version":"1.2.2","size":0,"sha256":"$goodDigest"}"""))
        assertNull("too big", Updates.parseManifest("""{"version":"1.2.2","size":${200L * 1024 * 1024},"sha256":"$goodDigest"}"""))
        assertNull("not json", Updates.parseManifest("<html>Not Found</html>"))
        assertNull("huge", Updates.parseManifest("{\"version\":\"" + "1".repeat(5000) + "\"}"))
    }

    @Test fun twoApkAssetsAreRefused() {
        val two = release().replace("\"assets\":[{", "\"assets\":[{\"name\":\"Island.apk\",\"size\":1,\"digest\":\"sha256:$goodDigest\",\"browser_download_url\":\"https://github.com/youraverageguy-123/island-drop/releases/download/v1.1.0/Island.apk\"},{")
        assertNull(Updates.parseRelease(two))
    }

    @Test fun downloadMustMatchSizeAndDigest() {
        val bytes = ByteArray(200_000) { (it * 31).toByte() }
        val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val out = ByteArrayOutputStream()
        val got = Updates.copyAndHash(ByteArrayInputStream(bytes), bytes.size.toLong(), { b, n -> out.write(b, 0, n) })
        assertEquals(hex, got)
        assertTrue(Updates.sameDigest(got!!, hex.uppercase()))
        assertEquals(bytes.size, out.size())

        // Longer than the release says: stops early, writes no more than expected.
        val longer = ByteArrayOutputStream()
        assertNull(Updates.copyAndHash(ByteArrayInputStream(bytes + ByteArray(10)), bytes.size.toLong(), { b, n -> longer.write(b, 0, n) }))
        assertTrue(longer.size() <= bytes.size)
        // Shorter: refused.
        assertNull(Updates.copyAndHash(ByteArrayInputStream(bytes.copyOf(1000)), bytes.size.toLong(), { _, _ -> }))
        // A different file of the right size: the digest doesn't match.
        val other = bytes.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val otherHex = Updates.copyAndHash(ByteArrayInputStream(other), other.size.toLong(), { _, _ -> })!!
        assertFalse(Updates.sameDigest(otherHex, hex))
    }

    @Test fun whatIsNewIsPlainShortText() {
        val long = "x".repeat(300)
        val r = Updates.parseManifest("""{"version":"1.6.1","size":5,"sha256":"$goodDigest","news":["One","","  **Two** `b`  ","[a](https://evil.example)\nb",7,"$long","six","seven","eight"]}""")!!
        assertEquals(listOf("One", "Two b", "ab", "x".repeat(109) + "\u2026", "six"), r.news)
        assertEquals("no direction tricks", listOf("abc"), Updates.parseManifest("""{"version":"1.6.1","size":5,"sha256":"$goodDigest","news":["a\u202Eb\u0007c"]}""")!!.news)
        assertEquals("not a list", emptyList<String>(), Updates.parseManifest("""{"version":"1.6.1","size":5,"sha256":"$goodDigest","news":"x"}""")!!.news)
        assertEquals("kept and read again", r, Updates.parseManifest(Updates.writeManifest(r)))
        val old = Updates.parseManifest("""{"version":"1.6.1","size":5,"sha256":"$goodDigest"}""")!!
        assertEquals("a release without the list", old, Updates.parseManifest(Updates.writeManifest(old)))
    }

    @Test fun theSheetComesOnceTheLineUntilClosed() {
        val r = Updates.parseManifest("""{"version":"1.6.1","size":5,"sha256":"$goodDigest"}""")!!
        assertEquals(Updates.Tell.Sheet, Updates.tell(r, "1.6.0", null, null))
        assertEquals(Updates.Tell.Sheet, Updates.tell(r, "1.6.0", "1.6.0", "1.6.0"))
        assertEquals(Updates.Tell.Line, Updates.tell(r, "1.6.0", "1.6.1", null))
        assertEquals(Updates.Tell.Nothing, Updates.tell(r, "1.6.0", "1.6.1", "1.6.1"))
        assertEquals("installed meanwhile", Updates.Tell.Nothing, Updates.tell(r, "1.6.1", null, null))
        assertEquals(Updates.Tell.Nothing, Updates.tell(null, "1.6.0", null, null))
    }
}
