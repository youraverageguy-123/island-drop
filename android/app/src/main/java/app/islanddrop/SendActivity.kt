package app.islanddrop

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import app.islanddrop.core.SafeName
import app.islanddrop.ui.IslandTheme
import app.islanddrop.ui.Outgoing
import app.islanddrop.ui.SendSheet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Share → Island. Hands the shared files / text to IslandService, which starts sending at once, and shows a sheet
 * over the sharing app with what is going and how far it got. Closing the sheet only hides it. Only real share
 * intents from apps on this phone get here.
 */
class SendActivity : ComponentActivity() {
    private companion object { const val MAX_FILES = 200 }

    /** What the sheet shows once the files are open and sending has started (null: still preparing). */
    private val prepared = androidx.compose.runtime.mutableStateOf<Prepared?>(null)
    class Prepared(val batch: String, val items: List<Outgoing>, val refused: Int)
    @Volatile private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        if (savedInstanceState != null) { finish(); return }   // recreated (rotation): the send is already running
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
        val text = if (shared.isNotEmpty()) null else runCatching {
            if (intent?.action == Intent.ACTION_PROCESS_TEXT) intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else intent?.getStringExtra(Intent.EXTRA_TEXT)
        }.getOrNull()?.take(1_000_000)
        val readable = shared.filter { ShareHandoff.mayRead(this, it) }.take(MAX_FILES)

        // The sheet shows at once ("Preparing…"); opening the files can take a while (a cloud photo is downloaded
        // by its app when opened), so that happens off the main thread.
        setContent {
            IslandTheme {
                val p = prepared.value
                SendSheet(p?.batch, p?.items ?: emptyList(), p?.refused ?: 0) { closeSheet() }
            }
        }

        // The read grant the sharing app gave belongs to this activity and ends when it finishes, before the
        // service gets to the files. So each file is opened here, while the activity (and the grant) is alive; an
        // open descriptor stays readable after the grant is gone, and the service reads from it (same process).
        Thread {
            val paired = PairStore(this).load() != null
            val opened = if (paired) readable.map { it to ShareHandoff.open(this, it) }.filter { it.second != null } else emptyList()
            runOnUiThread { start(paired, opened, shared.size, text) }
        }.start()
    }

    private fun start(paired: Boolean, opened: List<Pair<Uri, ShareHandoff.Item?>>, sharedCount: Int, text: String?) {
        val files = opened.map { it.second!! }
        if (closed || isFinishing) { files.forEach { it.close() }; return }
        if (!paired) {
            Toast.makeText(this, "Connect Island to your PC first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            closeSheet()
            return
        }
        val refused = sharedCount - files.size
        if (files.isEmpty() && text.isNullOrBlank()) {
            Toast.makeText(this, if (refused > 0) "Island couldn't open that" else "Nothing to send", Toast.LENGTH_SHORT).show()
            closeSheet()
            return
        }
        val batch = UUID.randomUUID().toString()
        val forward = Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
            .putExtra(IslandService.EXTRA_BATCH, batch)
        val key = if (files.isNotEmpty()) ShareHandoff.put(files) else null
        key?.let { forward.putExtra(IslandService.EXTRA_SHARE, it) }
        text?.let { forward.putExtra(IslandService.EXTRA_TEXT, it) }
        try {
            startForegroundService(forward)
        } catch (e: Exception) {
            key?.let(ShareHandoff::take)?.forEach { it.close() }
            Toast.makeText(this, "Island couldn't start sending", Toast.LENGTH_LONG).show()
            closeSheet()
            return
        }
        val items = opened.map { (uri, f) -> Outgoing(uri, f!!.name, f.mime, f.size) } +
            (if (files.isEmpty() && text != null) listOf(Outgoing(null, "Text", "text/plain", text.toByteArray().size.toLong(), text)) else emptyList())
        prepared.value = Prepared(batch, items, refused)
    }

    private fun closeSheet() {
        closed = true
        prepared.value?.let { IslandState.forgetBatch(it.batch) }
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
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

    /**
     * Island reads a shared or picked URI with its own rights, so only URIs the other app could hand over itself are
     * taken (no confused deputy): content:// only (a file:// URI would reach Island's private files), never one
     * of Island's own providers, and nothing that Island can read only through its persisted grant on the
     * folder picked for saving.
     */
    fun mayRead(context: Context, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        val provider = runCatching { context.packageManager.resolveContentProvider(authority, 0) }.getOrNull()
        if (provider != null && provider.packageName == context.packageName) return false
        val s = uri.toString()
        return context.contentResolver.persistedUriPermissions.none { p ->
            val granted = p.uri.toString()
            s == granted || s.startsWith("$granted/")
        }
    }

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
