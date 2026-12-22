package app.islanddrop

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

/** The phone's newest pictures, read only once photo access was given. */
object Gallery {
    data class Photo(val id: Long, val uri: Uri, val name: String, val mime: String, val size: Long, val at: Long,
                     val screenshot: Boolean, val fromIsland: Boolean, val folder: String = "", val owner: String? = null)

    enum class Access { None, Some, All }

    /** What to ask Android for. */
    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /** Some: Android 14's "only the photos I pick". */
    fun access(context: Context): Access {
        fun has(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            has(permissions[0]) -> Access.All
            Build.VERSION.SDK_INT >= 34 && has(permissions[1]) -> Access.Some
            else -> Access.None
        }
    }

    fun newest(context: Context, count: Int): List<Photo> = runCatching {
        val store = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.OWNER_PACKAGE_NAME)
        val list = ArrayList<Photo>(count)
        context.contentResolver.query(store, columns, "${MediaStore.Images.Media.IS_PENDING} = 0", null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC")?.use { c ->
            while (list.size < count && c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val size = c.getLong(3)
                if (size <= 0) continue
                val id = c.getLong(0)
                val path = c.getString(5).orEmpty()
                list.add(Photo(id, ContentUris.withAppendedId(store, id), name, c.getString(2) ?: "image/jpeg", size, c.getLong(4) * 1000L,
                    screenshot = path.contains("Screenshots", ignoreCase = true) || name.startsWith("Screenshot", ignoreCase = true),
                    fromIsland = c.getString(6) == context.packageName, folder = path, owner = c.getString(6)))
            }
        }
        list
    }.getOrDefault(emptyList())

    /** Calls back on the main thread whenever a picture came or went. Undo with the result. */
    fun watch(context: Context, changed: () -> Unit): () -> Unit {
        val app = context.applicationContext
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = changed()
        }
        val on = runCatching { app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer) }.isSuccess
        return { if (on) app.contentResolver.unregisterContentObserver(observer) }
    }
}
