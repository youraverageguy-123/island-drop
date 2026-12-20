package app.islanddrop

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import app.islanddrop.core.Lan
import java.io.ByteArrayOutputStream

/** The small picture that travels ahead of a photo or video, so the other side can show it while it's on its way. */
object Thumb {
    private const val SIDE = 320

    /**
     * Null for anything that isn't a picture, or that can't be read. Moves the file's read position, so it has to be
     * made before the file itself is read.
     */
    fun of(file: ShareHandoff.Item): ByteArray? = runCatching {
        if (file.size < 0) return null                       // a stream: what is read here would be missing later
        val picture = when {
            file.mime.startsWith("image/") -> image(file)
            file.mime.startsWith("video/") -> frame(file)
            else -> null
        } ?: return null
        pack(picture)
    }.getOrNull()

    private fun image(file: ShareHandoff.Item): Bitmap {
        // The decoder closes what it's given, so it gets its own descriptor.
        val source = ImageDecoder.createSource {
            AssetFileDescriptor(file.fd.parcelFileDescriptor.dup(), file.fd.startOffset, file.fd.declaredLength)
        }
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val k = SIDE.toFloat() / maxOf(w, h)
            if (k < 1f) decoder.setTargetSize((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
        }
    }

    private fun frame(file: ShareHandoff.Item): Bitmap? {
        val video = MediaMetadataRetriever()
        return try {
            video.setDataSource(file.fd.fileDescriptor, file.fd.startOffset, file.size)
            video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, SIDE, SIDE)
        } finally {
            runCatching { video.release() }
        }
    }

    private fun pack(picture: Bitmap): ByteArray? {
        for (quality in intArrayOf(80, 60, 40)) {
            val out = ByteArrayOutputStream()
            picture.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= Lan.MAX_THUMB) return out.toByteArray()
        }
        return null
    }

    /** A picture the PC sent along. Small by agreement, but checked: it comes from outside. */
    fun read(bytes: ByteArray?): Bitmap? = runCatching {
        if (bytes == null || bytes.size > Lan.MAX_THUMB) return null
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth !in 1..1024 || size.outHeight !in 1..1024) return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}
