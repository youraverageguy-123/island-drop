package app.islanddrop

import app.islanddrop.core.Updates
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
    const val CH_UPDATES = "updates"         // "Island 1.6.1 is here"
    const val CH_RING = "ring"               // "Your PC is ringing this phone" (the sound is played separately)
    const val ID_CONNECTION = 1
    const val ID_RING = 2
    const val ID_UPDATE = 3
    const val ID_CLIPBOARD = 4
    const val ID_SIGN = 9                    // "Your PC wants a signature"
    const val ID_NUMBER = 13                 // "Call 020…", from the PC
    const val ID_TICKET = 14                 // "Your ticket is on this phone"
    const val ID_TICKET_DUE = 15             // the ticket, around the time it is for
    const val ID_NOTE = 16                   // the note on the locked PC
    const val ID_BUDS = 17                   // "Let your earbuds go"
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
        nm.createNotificationChannel(NotificationChannel(CH_UPDATES, "Updates", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Pops up once, without a sound, when there is a new version of Island."
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_RING, "Ring my phone", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Shown while your PC makes this phone ring, with Stop. The alarm sound plays on its own, even on silent."
            setSound(null, null)
            enableVibration(false)
        })
    }

    /** Once per version. "Update" opens the app and starts, a tap opens it and asks, "Not now" leaves only Home's line. */
    fun update(context: Context, r: Updates.Release): Notification {
        val prefs = Prefs(context)
        val key = java.util.UUID.randomUUID().toString()
        prefs.updateKey = key
        val go = PendingIntent.getActivity(context, 41,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val what = r.news.firstOrNull() ?: "Tap to see it. Nothing is downloaded before you say so."
        return Notification.Builder(context, CH_UPDATES)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("Island ${r.version} is here")
            .setContentText(what)
            .setStyle(Notification.BigTextStyle().bigText(if (r.news.size < 2) what else r.news.joinToString("\n")))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Update", go).build())
            .addAction(Notification.Action.Builder(null, "Not now", serviceAction(context, IslandService.ACTION_UPDATE_LATER, r.version, 42)).build())
            .build()
    }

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
