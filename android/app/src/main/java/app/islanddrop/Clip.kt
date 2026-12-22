package app.islanddrop

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.widget.Toast
import app.islanddrop.core.EntryIds
import app.islanddrop.core.SafeName

/** Copy anything from the history to the clipboard: text as text, files and images as a pasteable item. */
object Clip {
    /** The type of a text that is a link to open, not only to keep (PROTOCOL.md "Links to open"). */
    const val OPEN_LINK = "text/uri-list"

    const val AUTHORITY = "app.islanddrop.clip"

    /**
     * The URI other apps paste from: content://app.islanddrop.clip/<entry id>/<time>/<name>. The time pins it to this
     * one entry: if the relay ever reused an id for a new file, an app still holding a grant for the old URI gets
     * nothing.
     */
    fun uriFor(e: ReceivedHistory.Entry): Uri =
        Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(e.id).appendPath(e.at.toString())
            .appendPath(SafeName.of(e.name)).build()

    /** True if something went onto the clipboard. toast: say so where Android doesn't (before Android 13). */
    fun copy(context: Context, e: ReceivedHistory.Entry, toast: Boolean = true): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = when {
            e.text != null -> ClipData.newPlainText("Island", e.text)
            e.uri != null && !e.sent -> ClipData(
                ClipDescription(e.name, arrayOf(e.mime.ifBlank { "application/octet-stream" })),
                ClipData.Item(uriFor(e)),
            )
            else -> return false
        }
        val ok = runCatching { cm.setPrimaryClip(clip) }.isSuccess
        if (ok && toast) Stores.takeBack.used(e.id)              // by hand; not the automatic copy of a picture
        if (ok && toast && Build.VERSION.SDK_INT < 33) {
            Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, "Copied", Toast.LENGTH_SHORT).show() }
        }
        return ok
    }

    /** A share chooser for an entry: text as text, files through the same read-only URI as Copy. */
    fun shareIntent(context: Context, e: ReceivedHistory.Entry): android.content.Intent {
        val send = if (e.text != null) {
            android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, e.text)
        } else {
            val uri = uriFor(e)
            android.content.Intent(android.content.Intent.ACTION_SEND).setType(e.mime.ifBlank { "application/octet-stream" })
                .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                .apply { clipData = ClipData.newRawUri(e.name, uri) }
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return android.content.Intent.createChooser(send, null).putExtra(android.content.Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(android.content.ComponentName(context, SendActivity::class.java)))
    }

    fun copyText(context: Context, text: String, toast: Boolean = true) {
        runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Island", text)) }
        if (toast && Build.VERSION.SDK_INT < 33) {
            Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, "Copied", Toast.LENGTH_SHORT).show() }
        }
    }
}

/**
 * Serves received files for pasting, read-only, by history id. Not exported: an app that pastes gets a temporary
 * read grant from the clipboard for the one item copied, nothing else. Reads go through Island's own access to the
 * saved file (MediaStore Downloads or the folder picked in Settings), so pasting works wherever it was saved.
 */
class ClipProvider : ContentProvider() {
    private fun entryFor(uri: Uri): ReceivedHistory.Entry? {
        val ctx = context ?: return null
        val segments = uri.pathSegments
        if (uri.authority != Clip.AUTHORITY || segments.size != 3 || !EntryIds.valid(segments[0])) return null
        val at = segments[1].toLongOrNull() ?: return null
        val e = Stores.history(ctx).all().firstOrNull { it.id == segments[0] && it.at == at } ?: return null
        return if (!e.sent && e.text == null && e.uri != null) e else null
    }

    /** Another app pastes or was given it. The system's own look at the clipboard (its preview) doesn't count. */
    private fun pastedByAnApp(): Boolean {
        val who = callingPackage ?: return false
        if (who == context!!.packageName) return false
        val flags = runCatching { context!!.packageManager.getApplicationInfo(who, 0).flags }.getOrDefault(0)
        return flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0
    }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = entryFor(uri)?.mime

    override fun getStreamTypes(uri: Uri, mimeTypeFilter: String): Array<String>? {
        val mime = entryFor(uri)?.mime ?: return null
        return if (ClipDescription.compareMimeTypes(mime, mimeTypeFilter)) arrayOf(mime) else null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read-only")
        val e = entryFor(uri) ?: throw java.io.FileNotFoundException("not a received file")
        if (pastedByAnApp()) Stores.takeBack.used(e.id)
        return context!!.contentResolver.openFileDescriptor(e.uri!!, "r")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                       sortOrder: String?): Cursor? {
        val e = entryFor(uri) ?: return null
        val cols = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) e.size else SafeName.of(e.name) })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
