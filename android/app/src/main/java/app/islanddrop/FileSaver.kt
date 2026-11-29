package app.islanddrop

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.OutputStream

/**
 * Where received files go: a folder the user picked (Storage Access Framework), or Downloads/Island
 * (MediaStore, no permission needed). A file stays "pending" (hidden) until it is complete, and is deleted
 * again if the transfer is declined or fails for good.
 */
class FileSaver(private val context: Context) {
    class Target(val uri: Uri, val label: String, val isMediaStore: Boolean)

    private val resolver get() = context.contentResolver

    fun mimeFor(name: String, given: String): String {
        if (given.isNotBlank() && given != "application/octet-stream") return given
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun usableTree(): Uri? {
        val tree = Prefs(context).saveTree ?: return null
        val ok = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        return if (ok) tree else null
    }

    fun folderLabel(): String = usableTree()?.let { labelOf(it) } ?: "Downloads/Island"

    fun labelOf(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return "chosen folder"
        val path = id.substringAfter(':', id)
        return path.ifEmpty { "Internal storage" }
    }

    fun create(name: String, mime: String): Target {
        val type = mimeFor(name, mime)
        usableTree()?.let { tree ->
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val uri = DocumentsContract.createDocument(resolver, parent, type, name)
                ?: throw java.io.IOException("Couldn't create the file in the chosen folder")
            return Target(uri, labelOf(tree), false)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Island")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw java.io.IOException("Couldn't create the file in Downloads")
        return Target(uri, "Downloads/Island", true)
    }

    /** The name the file really got (the folder may have added " (1)"), or null if unknown. */
    fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull()

    /** Current length of a file we write to, or -1 if it is gone or unreadable. */
    fun length(uri: Uri): Long =
        runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L

    fun open(uri: Uri, append: Boolean): OutputStream =
        resolver.openOutputStream(uri, if (append) "wa" else "w") ?: throw java.io.IOException("Can't write the file")

    fun finish(target: Uri) {
        if (isMediaStore(target)) {
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
    }

    fun discard(target: Uri) {
        runCatching {
            if (isMediaStore(target)) resolver.delete(target, null, null)
            else DocumentsContract.deleteDocument(resolver, target)
        }
    }

    fun isMediaStore(uri: Uri) = uri.authority == MediaStore.AUTHORITY

    fun viewIntent(uri: Uri, mime: String): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}
