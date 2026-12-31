package app.islanddrop

import android.app.AlarmManager
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateFormat
import app.islanddrop.core.AlongList
import java.util.Date

/** "It comes along": while nobody is at the PC, what its island watches is shown here, and leaves again when somebody is back. */
object Along {
    private const val FORGET = 2 * 3_600_000L
    private val list = AlongList()
    private val main = Handler(Looper.getMainLooper())
    private var heardAt = 0L                          // by the wall clock, to say it
    private var quiet = false
    private var app: Context? = null
    private val look = Runnable { check() }
    // The app's own delays stand still while the phone sleeps: whoever switches it on must not see old numbers.
    private val screen = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = check() }
    private var listening = false

    /** Any thread. The whole list, or "off". */
    fun heard(context: Context, body: Map<String, Any?>) {
        val c = context.applicationContext
        main.post {
            app = c
            if (body["off"] == true) return@post clear(c)
            val change = list.take(body["items"] as? List<*> ?: return@post, SystemClock.elapsedRealtime())
            heardAt = System.currentTimeMillis()
            change.gone.forEach { Notices.nm(c).cancel(Notices.ID_ALONG + it) }
            val back = if (quiet) list.now() else emptyList()
            quiet = false
            (back + change.show).associateBy { it.slot }.values.forEach { post(c, it) }
            plan(c)
        }
    }

    /** Has the timer ended, or the PC gone silent? */
    fun check() {
        val c = app ?: return
        val now = SystemClock.elapsedRealtime()
        list.timeUp(now)?.let { post(c, it) }
        val silent = if (list.waiting) now - list.heard else 0
        if (silent >= FORGET) return clear(c)
        if (silent >= AlongList.QUIET && !quiet) {
            quiet = true
            list.now().filter { !it.thing.ready }.forEach { post(c, it) }
        }
        plan(c)
    }

    /** Swiped away. */
    fun hide(key: String) { main.post { list.hide(key); app?.let { plan(it) } } }

    fun clear(c: Context) {
        quiet = false
        list.clear().forEach { Notices.nm(c).cancel(Notices.ID_ALONG + it) }
        plan(c)
    }

    private fun plan(c: Context) {
        val now = SystemClock.elapsedRealtime()
        val end = list.now().firstNotNullOfOrNull { it.thing.endsAt }
        val next = listOfNotNull(end, if (list.waiting) list.heard + (if (quiet) FORGET else AlongList.QUIET) else null).minOrNull()
        main.removeCallbacks(look)
        if (next != null) main.postDelayed(look, (next - now).coerceAtLeast(0) + 200)
        if (listening != (next != null)) runCatching {
            if (listening) c.unregisterReceiver(screen) else c.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_ON))
            listening = !listening
        }
        // The timer also rings out of sleep; to the second if the app may run without battery limits, as it asks for.
        val alarms = c.getSystemService(AlarmManager::class.java)
        val alarm = Notices.serviceAction(c, IslandService.ACTION_TIME_UP, "", 24)
        if (end == null) { alarms.cancel(alarm); return }
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, end, alarm)
            else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, end, alarm)
        }
    }

    private fun post(c: Context, s: AlongList.Show) {
        val t = s.thing
        val done = t.state >= AlongList.WRONG
        val silent = quiet && !done
        val text = when {
            t.ready -> if (t.timer) "The timer on your PC" else "Ready on your PC"
            t.state == AlongList.WRONG -> "It got stuck on your PC"
            silent -> "Last heard from your PC at ${DateFormat.getTimeFormat(c).format(Date(heardAt))}"
            t.state == AlongList.WAITING -> "Paused on your PC"
            else -> AlongList.line(t)
        }
        val b = Notification.Builder(c, if (s.alert) Notices.CH_INCOMING else Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle(if (t.ready && t.timer) "Time\u2019s up" else t.title)
            .setContentText(text)
            .setSubText(if (!done && !t.timer) "Your PC" else null)
            .setContentIntent(Notices.openApp(c))
            .setDeleteIntent(Notices.serviceAction(c, IslandService.ACTION_ALONG_HIDE, t.key, 20 + s.slot))
            .setOngoing(!done)
            .setAutoCancel(done)
            .setOnlyAlertOnce(!s.alert)
            .setShowWhen(false)
        val percent = t.percent
        if (!done && percent != null) b.setProgress(100, percent, false)
        // Nobody knows how large it gets: a bar that runs, as long as the PC is heard and it moves.
        else if (!done && !t.timer && t.state == AlongList.GOING) b.setProgress(0, 0, !quiet)
        t.endsAt?.let { b.setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true).setWhen(System.currentTimeMillis() + it - SystemClock.elapsedRealtime()) }
        // One chip next to the clock, for the first of them.
        if (!done && list.now().firstOrNull { !it.thing.ready }?.slot == s.slot) LiveChip.ask(b, if (t.endsAt != null) null else if (percent != null) "$percent%" else "PC")
        runCatching { Notices.nm(c).notify(Notices.ID_ALONG + s.slot, b.build()) }
    }
}
