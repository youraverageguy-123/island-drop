package app.islanddrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ComponentName
import android.content.Intent

/** Notification channels and builders. */
object Notices {
    const val CH_CONNECTION = "connection"   // the quiet "connected" notice the always-on service needs
    const val CH_INCOMING = "incoming"       // heads-up pop-up for files from the PC
    const val CH_ACTIVITY = "activity"       // sending progress, "saved", "sent"
    const val CH_RING = "ring"               // "Your PC is ringing this phone" (the sound is played separately)
    const val ID_CONNECTION = 1
    const val ID_RING = 2
    const val ID_UPDATE = 3
    const val ID_CLIPBOARD = 4
    const val ID_SIGN = 9                    // "Your PC wants a signature"
    const val ID_ALONG = 10                  // to 12: what the PC watches while nobody is there
    const val ID_WATCH = 8                   // "Go on with your video"
    const val ID_CLICKER = 7                 // "You're presenting on your PC"
    const val ID_SCAN = 6                    // "Your PC wants a scan"
    const val ID_SPOTIFY = 5                 // "Your PC wants to move music here" (Continue on phone)

    fun setup(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_CONNECTION, "Connection", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Shown while Island keeps its connection to your PC (Android requires it). You can hide it."
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_INCOMING, "Files from your PC", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Pops up when your PC sends something, with Pause and Decline."
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 60, 40, 60)
        })
        nm.createNotificationChannel(NotificationChannel(CH_ACTIVITY, "Transfers", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Sending progress and saved files."
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_RING, "Ring my phone", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while your PC makes this phone ring, with Stop. The alarm sound plays on its own, even on silent."
            setSound(null, null)
            enableVibration(false)
        })
    }

    fun update(context: Context, version: String): Notification =
        Notification.Builder(context, CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("Island $version is available")
            .setContentText("Tap to update (About › Update)")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()

    /** Share a received item with another app (Island itself left out: it would send it straight back). */
    fun share(context: Context, e: ReceivedHistory.Entry, request: Int): PendingIntent =
        PendingIntent.getActivity(context, request, Clip.shareIntent(context, e).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE)

    /** An action delivered to IslandService (Pause, Decline, …). */
    fun serviceAction(context: Context, action: String, id: String, request: Int): PendingIntent =
        PendingIntent.getService(context, request,
            Intent(context, IslandService::class.java).setAction(action).putExtra(IslandService.EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun connection(context: Context, text: String): Notification =
        Notification.Builder(context, CH_CONNECTION)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("Island")
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setShowWhen(false)
            .build()

    fun nm(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java)
}
