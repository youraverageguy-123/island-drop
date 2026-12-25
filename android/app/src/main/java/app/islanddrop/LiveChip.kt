package app.islanddrop

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Bundle

/**
 * Android 16's live chip: progress next to the clock while another app is open, instead of a pop-up over it.
 * Asked for with the notification's extras, so the app still builds against Android 15's SDK. A phone maker may
 * leave the chip out, and only the posted notification tells: `works` looks at it.
 */
object LiveChip {
    private const val PROMOTED = 0x00040000                               // Notification.FLAG_PROMOTED_ONGOING
    @Volatile var known: Boolean? = null
        private set

    fun possible(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 36 || known == false) return false
        return runCatching {
            NotificationManager::class.java.getMethod("canPostPromotedNotifications").invoke(Notices.nm(context)) as Boolean
        }.getOrDefault(false)
    }

    /** `text`: under 7 letters, or the chip may show its icon only. None: the notification's own countdown. */
    fun ask(b: Notification.Builder, text: String?): Notification.Builder {
        if (Build.VERSION.SDK_INT < 36) return b
        b.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
        if (text != null) runCatching { Notification.Builder::class.java.getMethod("setShortCriticalText", String::class.java).invoke(b, text) }
        return b.setColor(0xFF4CC9F0.toInt())
    }

    /** Did the posted notification get its chip? null: it is no longer up, so there's no telling. */
    fun works(context: Context, id: Int): Boolean? {
        val up = runCatching { Notices.nm(context).activeNotifications.firstOrNull { it.id == id } }.getOrNull() ?: return null
        return ((up.notification.flags and PROMOTED) != 0).also { known = it }
    }
}
