package app.islanddrop

import android.annotation.SuppressLint
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import app.islanddrop.core.Updates
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks GitHub for a newer Island, downloads it into the app's private cache and hands it to Android's
 * installer (through OpenActivity, which asks for the install permission the first time). Network calls block:
 * run them off the main thread.
 */
class Updater(private val context: Context) {
    companion object {
        const val AUTHORITY = "app.islanddrop.updates"
        private const val APK = "application/vnd.android.package-archive"

        // No HTTPS → HTTP redirects. GitHub sends the download on to its own storage host; the size and SHA-256
        // check below is what makes the bytes trustworthy, wherever they came from.
        private val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.MINUTES)
                .build()
        }

        /** One download at a time for the whole app (the screen and the service share it). */
        val busy = AtomicBoolean(false)

        fun dir(context: Context) = File(context.cacheDir, "updates")

        /** After an update (MY_PACKAGE_REPLACED): the installed APK isn't needed any more. */
        fun clear(context: Context) {
            dir(context).listFiles()?.forEach { it.delete() }
        }

        /** SHA-256 of each signing certificate, oldest first (the last one is the key it is signed with now). */
        private fun signers(info: PackageInfo?): List<String> {
            val s = info?.signingInfo ?: return emptyList()
            val certs = if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
            return certs.orEmpty().map { c ->
                MessageDigest.getInstance("SHA-256").digest(c.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }

        fun installedVersion(context: Context): String =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"
    }

    /**
     * The newest release if it is newer than this app, null if this app is up to date. Throws on network errors.
     * Reads the release's update.json first (no rate limit), then GitHub's API.
     */
    fun check(): Updates.Release? {
        val fromManifest = runCatching { fetch(Updates.MANIFEST, json = false)?.let(Updates::parseManifest) }.getOrNull()
        val release = fromManifest ?: fetch(Updates.API, json = true)?.let(Updates::parseRelease) ?: return null
        val newer = if (Updates.isNewer(release.version, installedVersion(context))) release else null
        val prefs = Prefs(context)
        prefs.lastUpdateCheck = System.currentTimeMillis()
        prefs.foundUpdate = newer
        IslandState.update.value = newer
        return newer
    }

    /** A small HTTPS answer as text, null if there is none (404). */
    private fun fetch(url: String, json: Boolean): String? {
        val req = Request.Builder().url(url)
            .header("Accept", if (json) "application/vnd.github+json" else "application/json")
            .header("User-Agent", "Island-Android")
            .build()
        http.newCall(req).execute().use { res ->
            if (res.code == 404) return null
            if ((res.code == 403 || res.code == 429) && json) {
                throw IOException("GitHub is limiting update checks from this network for now. Try again on Wi-Fi or in an hour.")
            }
            if (!res.isSuccessful) throw IOException("GitHub answered ${res.code}")
            if (!res.request.url.isHttps) throw IOException("not HTTPS")
            val body = res.body ?: throw IOException("empty answer")
            if (body.contentLength() > Updates.MAX_JSON_BYTES) throw IOException("answer too large")
            val bytes = body.byteStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    if (out.size() + r > Updates.MAX_JSON_BYTES) throw IOException("answer too large")
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        }
    }

    /** Downloads the APK and checks its size and SHA-256 against the release. Returns the file, or throws. */
    fun download(release: Updates.Release, progress: (Float) -> Unit): File {
        if (!busy.compareAndSet(false, true)) throw IOException("an update is already downloading")
        try {
            return downloadChecked(release, progress)
        } finally {
            busy.set(false)
        }
    }

    private fun downloadChecked(release: Updates.Release, progress: (Float) -> Unit): File {
        val dir = dir(context)
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }   // an older or half-finished download
        val final = File(dir, "Island-${release.version}.apk")
        // Written under a name the file provider never serves, and only renamed once every check passed.
        val out = File(dir, "download-${System.nanoTime()}.part")
        val req = Request.Builder().url(release.url).header("User-Agent", "Island-Android").build()
        val hex = try { http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("GitHub answered ${res.code}")
            if (!res.request.url.isHttps) throw IOException("not HTTPS")
            val body = res.body ?: throw IOException("empty download")
            val length = body.contentLength()
            if (length >= 0 && length != release.size) throw IOException("the download has the wrong size")
            out.outputStream().use { file ->
                body.byteStream().use { input ->
                    Updates.copyAndHash(input, release.size, { b, n -> file.write(b, 0, n) }) { done ->
                        progress(done.toFloat() / release.size)
                    }
                }
            }
        } } catch (e: Exception) {
            out.delete()   // a broken or cancelled download leaves nothing behind
            throw e
        }
        if (hex == null || !Updates.sameDigest(hex, release.sha256)) {
            out.delete()
            throw IOException("the download didn't match the release's checksum, so it wasn't installed")
        }
        val why = verifyApk(out)
        if (why != null) {
            out.delete()
            throw IOException(why)
        }
        if (!out.renameTo(final)) {
            out.delete()
            throw IOException("couldn't save the download")
        }
        return final
    }

    /**
     * The checksum only proves the file is the one on the release page. This proves it is an update of THIS app:
     * the same package, a higher version code, and signed by the same key as the installed app (Android would
     * refuse a different key for the same package, but a look-alike under another package name would be offered
     * as a fresh install). Null if it passes, otherwise why not.
     */
    private fun verifyApk(file: File): String? = runCatching {
        val pm = context.packageManager
        // Both flags: Android 10 and 13 read a file's signature only for the old one, and leave signingInfo empty without
        // it. What is compared below is signingInfo all the same.
        @Suppress("DEPRECATION")
        @SuppressLint("PackageManagerGetSignatures")
        val apk = pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "the download isn't a valid app"
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        when {
            apk.packageName != context.packageName -> "the download is a different app (${apk.packageName.take(60)})"
            apk.longVersionCode <= installed.longVersionCode -> "the download isn't newer than this app"
            signers(apk).isEmpty() || signers(installed).isEmpty() -> "couldn't read the download's signature"
            // The key the installed app is signed with NOW must be in the new APK's signing history: the same key,
            // or a later one it was rotated to. An APK signed only with an older key from the history (the public
            // debug key, once a phone has the rotated release) is refused here as well as by Android.
            signers(installed).last() !in signers(apk) -> "the download isn't signed by Island's key"
            else -> null
        }
    }.getOrElse { "couldn't check the download" }

    /** OpenActivity installs it: Android shows its own "Update Island?" screen. */
    fun installIntent(file: File): Intent =
        OpenActivity.intent(context, Uri.parse("content://$AUTHORITY/${file.name}"), APK, Updates.ASSET)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Serves only the downloaded update (cache/updates/Island-<version>.apk), read-only. Not exported: other apps
 * can read a file only through a one-time grant on the installer intent.
 */
class UpdateFileProvider : ContentProvider() {
    private val name = Regex("^Island-[0-9]{1,6}(\\.[0-9]{1,6}){0,3}\\.apk$")

    private fun fileFor(uri: Uri): File? {
        val ctx = context ?: return null
        val segments = uri.pathSegments
        if (uri.authority != Updater.AUTHORITY || segments.size != 1 || !name.matches(segments[0])) return null
        val dir = Updater.dir(ctx).canonicalFile
        val file = File(dir, segments[0]).canonicalFile
        return if (file.parentFile == dir && file.isFile) file else null
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = if (fileFor(uri) != null) "application/vnd.android.package-archive" else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        val file = fileFor(uri) ?: throw java.io.FileNotFoundException("no such update")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor? {
        val file = fileFor(uri) ?: return null
        val cols = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) file.length() else Updates.ASSET })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
