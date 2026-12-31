package app.islanddrop

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import app.islanddrop.core.Drain
import app.islanddrop.core.FaceWatch
import app.islanddrop.core.MiniJson
import app.islanddrop.core.PhoneNumber
import app.islanddrop.core.Ticket
import app.islanddrop.core.asList
import app.islanddrop.core.asMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Locale

/** The tickets from the PC, kept on this phone until a day after they were for. */
object Tickets {
    private val _all = MutableStateFlow<List<Ticket>?>(null)
    val all: StateFlow<List<Ticket>?> = _all
    private fun file(context: Context) = File(context.applicationContext.filesDir, "tickets.json")

    @Synchronized
    fun load(context: Context): List<Ticket> {
        val now = System.currentTimeMillis()
        val was = _all.value ?: runCatching {
            MiniJson.parse(file(context).readText()).asList().mapNotNull { m -> m.asMap().let { t -> (t["key"] as? String)?.let { Ticket.read(t, it, now) } } }
        }.getOrDefault(emptyList())
        val keep = Ticket.keep(was, now)
        if (keep != _all.value) { _all.value = keep; if (keep.size != was.size) save(context, keep) }
        return keep
    }

    @Synchronized
    fun add(context: Context, t: Ticket) {
        val all = Ticket.keep(load(context).filter { it.bits != t.bits } + t, System.currentTimeMillis())
        _all.value = all
        save(context, all)
    }

    @Synchronized
    fun drop(context: Context, key: String) {
        val all = load(context).filter { it.key != key }
        _all.value = all
        save(context, all)
    }

    private fun save(context: Context, all: List<Ticket>) {
        runCatching {
            val f = file(context)
            if (all.isEmpty()) { f.delete(); return }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(MiniJson.write(all.map { it.write() }))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }
}

/** The note on the locked PC, as this phone knows it. Null: there is none. */
object DoorNote {
    data class Now(val text: String, val sent: Boolean = false, val refused: Boolean = false)
    val now = MutableStateFlow<Now?>(null)
    /** To the PC, while the service runs. */
    @Volatile var change: ((String) -> Unit)? = null
}

/** What the PC's Toolbox does together with this phone. Everything here is asked for by the paired PC, and nothing dials, writes or switches by itself. */
class PcTools(private val service: IslandService, private val main: Handler, private val send: (String, Map<String, Any?>) -> Boolean) {
    private val prefs = service.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val drain = Drain(prefs.getFloat("idleDrain", 0f).toDouble())
    private val face = Face()
    private var toldAlarm = -1L

    /** For the state the PC is told: when the next alarm rings, and what the phone uses while it lies around. */
    fun state(): Map<String, Any?> = buildMap {
        toldAlarm = nextAlarm()
        put("alarm", toldAlarm)
        if (drain.rate > 0) put("idle", Math.round(drain.rate * 100) / 100.0)
    }
    val can get() = "number ticket note buds" + if (face.possible) " face" else ""

    private fun nextAlarm(): Long = runCatching { service.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime }.getOrNull() ?: 0L

    private val heard = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> if (nextAlarm() != toldAlarm) service.stateChanged()
                Intent.ACTION_SCREEN_OFF -> { if (!charging && level >= 0) drain.rest(level, SystemClock.elapsedRealtime()); face.screen(false) }
                Intent.ACTION_SCREEN_ON -> { battery(level, charging); drain.stir(); face.screen(true) }
            }
        }
    }
    private var level = -1
    private var charging = false

    /** From the service, whenever the battery says something. */
    fun battery(level: Int, charging: Boolean) {
        this.level = level
        this.charging = charging
        if (charging) return drain.stir()
        if (drain.now(level, SystemClock.elapsedRealtime())) prefs.edit().putFloat("idleDrain", drain.rate.toFloat()).apply()
    }

    fun start() {
        val f = IntentFilter().apply { addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) service.registerReceiver(heard, f, Context.RECEIVER_NOT_EXPORTED) else service.registerReceiver(heard, f)
        DoorNote.change = { text -> service.off { if (!send("note", mapOf("text" to text))) DoorNote.now.value = DoorNote.now.value?.copy(refused = true) } }
    }

    fun close() {
        runCatching { service.unregisterReceiver(heard) }
        DoorNote.change = null
        main.removeCallbacks(gone)
        noteOff()
        face.close()
    }

    @Volatile private var here = false
    private val gone = Runnable {
        if (!here) { face.want(false); noteOff() }
    }
    private fun noteOff() {
        DoorNote.now.value = null
        Notices.nm(service).cancel(Notices.ID_NOTE)
    }

    /** A connection to the PC came or went, on this Wi-Fi or over the internet: all of this works the same way over both. */
    fun link(here: Boolean) {
        this.here = here
        main.removeCallbacks(gone)
        if (here) wants() else main.postDelayed(gone, 3 * 60_000L) // a short gap changes nothing
    }

    /** With each question for this phone's state the PC says what it would like to hear about by itself. Kept, as this app may be started again in between. */
    fun wanted(body: Map<String, Any?>) {
        val w = body["wants"] as? String ?: return
        prefs.edit().putString("pcWants", w.take(100)).apply()
        if (here) wants()
    }
    private fun wants() {
        face.want("face" in (prefs.getString("pcWants", "") ?: "").split(' '))
        face.again()
    }

    /** Every five minutes. */
    fun beat() {
        face.look(3_000)
        val now = System.currentTimeMillis()
        val due = Tickets.load(service).firstOrNull { Ticket.due(it, now) }
        val nm = Notices.nm(service)
        if (due == null) { nm.cancel(Notices.ID_TICKET_DUE); return }
        if (prefs.getString("ticketDue", null) == due.key) return      // shown before: whoever has swiped it away doesn't want it back
        prefs.edit().putString("ticketDue", due.key).apply()
        nm.notify(Notices.ID_TICKET_DUE, notice(Notices.CH_ACTIVITY, due.time.ifEmpty { "Your ticket" }, due.seat.ifEmpty { "Tap to show its code" }, 32, TicketActivity.open(service, due.key)).build())
    }

    fun onSignal(kind: String, body: Map<String, Any?>): Boolean {
        when (kind) {
            "number" -> number(body)
            "ticket" -> ticket(body)
            "note" -> note(body)
            "buds" -> buds(body)
            "buds-go" -> letGo(body)
            else -> return false
        }
        return true
    }

    private fun id(body: Map<String, Any?>) = (body["id"] as? String)?.takeIf { Scan.ID.matches(it) }
    private fun notice(channel: String, title: String, text: String, request: Int, open: Intent): Notification.Builder = Notification.Builder(service, channel)
        .setSmallIcon(R.drawable.ic_stat_island).setContentTitle(title).setContentText(text).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(service, request, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))

    /** Straight away if the phone is in somebody's hand and may open things, else behind a notification. */
    private fun show(open: Intent, notice: Int, request: Int, title: String, text: String): Boolean {
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (HomeScreen.inUse(service) && Settings.canDrawOverlays(service) && runCatching { service.startActivity(open) }.isSuccess) return true
        Notices.nm(service).notify(notice, notice(Notices.CH_INCOMING, title, text, request, open).setTimeoutAfter(10 * 60_000L).build())
        return false
    }

    /** A number from the PC: the dialer with the number in it, or a chat with it. Calling and writing is up to the user. */
    private fun number(body: Map<String, Any?>) {
        val id = id(body) ?: return
        val number = PhoneNumber.valid(body["number"]) ?: return
        val write = body["how"] == "write"
        val open = if (!write) Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)) else chat(number) ?: Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
        main.post {
            val opened = show(open, Notices.ID_NUMBER, 31, if (write) "Write to $number" else "Call $number", "From your PC. Tap to go on")
            service.off { send("numbered", mapOf("id" to id, "state" to if (opened) "open" else "tap")) }
        }
    }

    private fun chat(number: String): Intent? {
        val app = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { p -> runCatching { service.packageManager.getPackageInfo(p, 0) }.isSuccess } ?: return null
        val full = if (number.startsWith("+")) number else {
            val phone = service.getSystemService(TelephonyManager::class.java)
            val land = listOf(phone?.simCountryIso, phone?.networkCountryIso, Locale.getDefault().country).firstOrNull { !it.isNullOrBlank() } ?: return null
            PhoneNumberUtils.formatNumberToE164(number, land.uppercase(Locale.ROOT)) ?: return null
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=" + full.drop(1))).setPackage(app)
    }

    private val coming = HashMap<String, Int>()

    private fun ticket(body: Map<String, Any?>) {
        val id = id(body) ?: return
        val n = (body["n"] as? Double)?.toInt() ?: 1
        val of = ((body["of"] as? Double)?.toInt() ?: 1).coerceIn(1, 6)
        val t = Ticket.read(body, "$id.$n", System.currentTimeMillis()) ?: return
        Tickets.add(service, t)
        val have = synchronized(coming) { if (coming.size > 20) coming.clear(); (coming[id] ?: 0).plus(1).also { coming[id] = it } }
        if (have < of) return
        Notices.nm(service).notify(Notices.ID_TICKET, notice(Notices.CH_INCOMING, if (of > 1) "Your $of tickets are on this phone" else "Your ticket is on this phone",
            listOf(t.time, "opens without internet").filter { it.isNotEmpty() }.joinToString(", "), 33, TicketActivity.open(service, "$id.1")).build())
        service.off { send("ticketed", mapOf("id" to id)) }
        beat()
    }

    private fun note(body: Map<String, Any?>) {
        val nm = Notices.nm(service)
        if (body["on"] != true) { DoorNote.now.value = null; nm.cancel(Notices.ID_NOTE); return }
        val text = (body["text"] as? String ?: "").take(120)
        DoorNote.now.value = DoorNote.Now(text, sent = body["changed"] == true, refused = body["changed"] == false)
        nm.notify(Notices.ID_NOTE, notice(Notices.CH_ACTIVITY, "Your note on the PC", text, 34, Intent(service, NoteActivity::class.java)).setAutoCancel(false)
            .setTimeoutAfter(24 * 3600_000L).setStyle(Notification.BigTextStyle().bigText(text)).addAction(Notification.Action.Builder(null, "Change it",
                PendingIntent.getActivity(service, 34, Intent(service, NoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)).build()).build())
    }

    /** Something has started to play on the PC: which earbuds are on this phone, and is somebody talking through them? */
    private fun buds(body: Map<String, Any?>) {
        val id = id(body) ?: return
        val audio = service.getSystemService(AudioManager::class.java)
        val on = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
        val busy = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION || audio.mode == AudioManager.MODE_RINGTONE
        service.off { send("buds", mapOf("id" to id, "name" to (on?.productName?.toString()?.take(60) ?: ""), "busy" to busy)) }
    }

    /** They hold on to this phone. Android lets only its own settings make them let go. */
    private fun letGo(body: Map<String, Any?>) {
        val name = (body["name"] as? String)?.filter { it.code >= 0x20 }?.take(60)?.ifBlank { null } ?: "Your earbuds"
        main.post { show(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), Notices.ID_BUDS, 35, "Let $name go", "Tap, then disconnect them. Your PC takes over") }
    }

    /**
     * Phone face down. While the screen is on its position is read five times a second, as turning the picture does anyway. With the
     * screen off it is read for some seconds only: right after it went off, when something comes close to the screen, when the phone
     * comes to rest or is moved, and every five minutes. The sensor for "close" alone is not enough: on some phones only a finger sets it off.
     */
    private inner class Face : SensorEventListener {
        private val sensors = service.getSystemService(SensorManager::class.java)
        private val power = service.getSystemService(PowerManager::class.java)
        private val near = sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        private val weight = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        private val rests = sensors?.getDefaultSensor(Sensor.TYPE_STATIONARY_DETECT)
        private val moves = sensors?.getDefaultSensor(Sensor.TYPE_MOTION_DETECT)
        val possible = weight != null
        private val watch = FaceWatch()
        private val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "island:face").apply { setReferenceCounted(false) }
        private var thread: HandlerThread? = null
        private var hand: Handler? = null
        private var on = false
        private var reading = false
        private val rested: TriggerEventListener = object : TriggerEventListener() {
            override fun onTrigger(e: TriggerEvent?) { look(4_000); arm(moved, moves) }
        }
        private val moved: TriggerEventListener = object : TriggerEventListener() {
            override fun onTrigger(e: TriggerEvent?) { look(6_000); arm(rested, rests) }
        }

        @Synchronized
        private fun arm(listener: TriggerEventListener, sensor: Sensor?) {
            if (on && !watch.lit && sensor != null) runCatching { sensors.requestTriggerSensor(listener, sensor) }
        }

        @Synchronized
        fun want(yes: Boolean) {
            if (!possible || yes == on) return
            if (!yes) return close()
            on = true
            val t = HandlerThread("face").apply { start() }
            thread = t
            hand = Handler(t.looper)
            watch.lit = power.isInteractive
            if (near != null) sensors.registerListener(this, near, SensorManager.SENSOR_DELAY_NORMAL, hand)
            if (!watch.lit) { look(4_000); arm(rested, rests) }
            read()
        }

        @Synchronized
        fun close() {
            on = false
            sensors?.unregisterListener(this)
            for ((l, s) in listOf(rested to rests, moved to moves)) if (s != null) runCatching { sensors?.cancelTriggerSensor(l, s) }
            reading = false
            if (wake.isHeld) runCatching { wake.release() }
            thread?.quitSafely()
            thread = null
            hand = null
            if (watch.down) { watch.down = false; hush(false) }
        }

        @Synchronized
        fun screen(lit: Boolean) {
            if (!on) return
            watch.lit = lit
            if (lit) {
                for ((l, s) in listOf(rested to rests, moved to moves)) if (s != null) runCatching { sensors.cancelTriggerSensor(l, s) }
                read()
            } else {
                look(10_000)                                        // switched off, then laid down
                arm(rested, rests)
            }
        }

        @Synchronized
        fun look(ms: Long) {
            if (!on) return
            watch.look(SystemClock.elapsedRealtime(), ms)
            if (!watch.lit) runCatching { wake.acquire(ms + 1_000) }
            read()
        }

        /** The PC may have missed it: it was away, or has only just been started. */
        fun again() { if (watch.down) service.off { send("face", mapOf("down" to true)) } }

        @Synchronized
        private fun read() {
            val yes = on && watch.reads(SystemClock.elapsedRealtime())
            if (yes == reading) return
            reading = yes
            if (yes) { watch.begin(); sensors.registerListener(this, weight, SensorManager.SENSOR_DELAY_NORMAL, hand) }
            else { sensors.unregisterListener(this, weight); if (wake.isHeld) runCatching { wake.release() } }
        }

        override fun onSensorChanged(e: SensorEvent) {
            if (e.sensor.type == Sensor.TYPE_PROXIMITY) { watch.close = e.values[0] < e.sensor.maximumRange; return look(4_000) }
            val said = synchronized(this) {
                if (!reading) return
                watch.feel(e.values[0], e.values[1], e.values[2], SystemClock.elapsedRealtime()).also { read() }
            } ?: return
            hush(said)
            service.off { send("face", mapOf("down" to said)) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        /** The phone itself goes quiet only if the user has allowed that, and gets back what it had. */
        private fun hush(quiet: Boolean) {
            val nm = service.getSystemService(NotificationManager::class.java)
            if (!nm.isNotificationPolicyAccessGranted) return
            runCatching {
                if (quiet) {
                    if (!prefs.getBoolean("faceQuiet", false) || nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return
                    prefs.edit().putBoolean("faceHushed", true).commit()
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                } else if (prefs.getBoolean("faceHushed", false)) {
                    prefs.edit().putBoolean("faceHushed", false).apply()
                    if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                }
            }
        }
        init { hush(false) }                                    // the app was ended while the phone lay on its face
    }
}
