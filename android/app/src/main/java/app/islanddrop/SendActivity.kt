package app.islanddrop

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import app.islanddrop.core.SafeName
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Share → Island. Invisible: hands the shared files / text to IslandService (which sends them at once,
 * with a progress notification) and closes. Only real share intents from apps on this phone get here.
 */
class SendActivity : Activity() {
    private companion object { const val MAX_FILES = 200 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PairStore(this).load() == null) {
            Toast.makeText(this, "Pair Island with your PC first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        val shared = mutableListOf<Uri>()
        // Extras come from any app: a malformed parcel must not crash Island's process (and its service).
        runCatching {
            when (intent?.action) {
                Intent.ACTION_SEND -> {
                    @Suppress("DEPRECATION")
                    (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let(shared::add)
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.filterNotNull()?.let(shared::addAll)
                }
            }
            intent?.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { if (it !in shared) shared.add(it) } }
        }
        // The read grant the sharing app gave belongs to this activity and ends when it finishes, before the
        // service gets to the files. So each file is opened here, while the grant holds; an open descriptor
        // stays readable after the grant is gone, and the service reads from it (same process).
        val files = shared.filter(::mayRead).take(MAX_FILES).mapNotNull { ShareHandoff.open(this, it) }
        val refused = shared.size - files.size
        val text = if (shared.isNotEmpty()) null else runCatching {
            if (intent?.action == Intent.ACTION_PROCESS_TEXT) intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else intent?.getStringExtra(Intent.EXTRA_TEXT)
        }.getOrNull()?.take(1_000_000)
        if (files.isEmpty() && text.isNullOrBlank()) {
            Toast.makeText(this, if (refused > 0) "Island couldn't open that" else "Nothing to send", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val forward = Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
        val key = if (files.isNotEmpty()) ShareHandoff.put(files) else null
        key?.let { forward.putExtra(IslandService.EXTRA_SHARE, it) }
        text?.let { forward.putExtra(IslandService.EXTRA_TEXT, it) }
        try {
            startForegroundService(forward)
        } catch (e: Exception) {
            key?.let(ShareHandoff::take)?.forEach { it.close() }
            Toast.makeText(this, "Island couldn't start sending", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val what = if (files.size > 1) "${files.size} files" else if (files.size == 1) "1 file" else "text"
        Toast.makeText(this, if (refused > 0) "Sending $what to your PC ($refused couldn't be opened)" else "Sending $what to your PC",
            Toast.LENGTH_SHORT).show()
        finish()
    }

    /**
     * Island reads a shared URI with its own rights, so only URIs the sharing app could hand over itself are
     * taken (no confused deputy): content:// only (a file:// URI would reach Island's private files), never one
     * of Island's own providers, and nothing that Island can read only through its persisted grant on the
     * folder picked for saving.
     */
    private fun mayRead(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        val provider = runCatching { packageManager.resolveContentProvider(authority, 0) }.getOrNull()
        if (provider != null && provider.packageName == packageName) return false
        val s = uri.toString()
        return contentResolver.persistedUriPermissions.none { p ->
            val granted = p.uri.toString()
            s == granted || s.startsWith("$granted/")
        }
    }
}

/**
 * Shared files opened by SendActivity, handed to IslandService in memory (both run in Island's process; an
 * open file descriptor can't travel in a service Intent). The service takes each batch at once.
 */
object ShareHandoff {
    class Item(val name: String, val mime: String, val size: Long, val fd: AssetFileDescriptor) {
        fun close() { runCatching { fd.close() } }
    }

    private val pending = ConcurrentHashMap<String, List<Item>>()

    /** Opens a file while the caller still holds its read grant; null if it can't be opened. */
    fun open(context: Context, uri: Uri): Item? = runCatching {
        val resolver = context.contentResolver
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
            }
        }
        val mime = runCatching { resolver.getType(uri) }.getOrNull()?.take(200)
        val fd = resolver.openAssetFileDescriptor(uri, "r") ?: return null
        // Exact length when the provider knows it (a regular file); -1 = a stream, measured by the service.
        val size = if (fd.length != AssetFileDescriptor.UNKNOWN_LENGTH) fd.length
            else runCatching { fd.parcelFileDescriptor.statSize }.getOrDefault(-1L)
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { '.' in it } ?: "file"
        Item(SafeName.of(name?.takeIf { it.isNotBlank() } ?: fallback), mime ?: "application/octet-stream", size, fd)
    }.getOrNull()

    fun put(items: List<Item>): String = UUID.randomUUID().toString().also { pending[it] = items }
    fun take(key: String): List<Item>? = pending.remove(key)
}

/** Starts the connection again after a reboot or an app update. */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) runCatching { Updater.clear(context) }
        if (PairStore(context).load() != null) runCatching { IslandService.start(context) }
    }
}
