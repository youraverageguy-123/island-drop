package app.islanddrop

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.core.PdfPages
import app.islanddrop.core.ScanPick
import app.islanddrop.ui.IslandTheme
import app.islanddrop.ui.Outgoing
import app.islanddrop.ui.ScanSheet
import app.islanddrop.ui.SendSheet
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where a scan's photos are until they are sent, and how the PC hears about it. */
object Scan {
    val ID = Regex("^[A-Za-z0-9_-]{8,40}$")

    /** To the PC, while the service runs: which scan, what is happening ("open", "away", "pages", "making", "cancelled"), pages, file name. */
    @Volatile var tell: ((String, String, Int, String?) -> Unit)? = null

    fun folder(context: Context, id: String) = File(File(context.cacheDir, "scan"), id)

    /** Photos of scans that were never sent. */
    fun sweep(context: Context) {
        val old = System.currentTimeMillis() - 24 * 3600_000L
        File(context.cacheDir, "scan").listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    fun intent(context: Context, id: String): Intent = Intent(context, ScanActivity::class.java).putExtra("id", id)

    /** Upright, at most `side` pixels, without the place and time a camera writes into its photos. */
    fun photo(file: File, side: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val k = side.toFloat() / maxOf(info.size.width, info.size.height)
        if (k < 1f) decoder.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
    }

    private fun jpeg(b: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    /** One page: a picture. More: one PDF. */
    fun make(pages: List<File>, into: File) {
        into.outputStream().buffered().use { out ->
            if (pages.size == 1) {
                val b = photo(pages[0], 4000)
                out.write(jpeg(b, 92))
                b.recycle()
                return
            }
            val pdf = PdfPages(out, pages.size)
            for (p in pages) {
                val b = photo(p, 2400)
                pdf.add(jpeg(b, 85), b.width, b.height)
                b.recycle()
            }
            pdf.finish()
        }
    }

    fun name(pages: Int) = if (pages == 1) "Scan, 1 page.jpg" else "Scan, $pages pages.pdf"

    // ── with the phone's whole camera app ─────────────────────────────────────
    // A camera opened "for one photo" leaves out its own document scanner. Opened like from its icon it has everything,
    // but hands nothing back: what it saves meanwhile is found in the gallery and copied here.
    private val _pages = MutableStateFlow<List<File>>(emptyList())
    val pages: StateFlow<List<File>> = _pages
    /** The scan's own screen is in front: no island over it. */
    @Volatile var front = false
    private val worker by lazy { Handler(HandlerThread("scan").apply { start() }.looper) }
    private var live: Live? = null
    private class Live(val app: Context, val id: String, val from: Long, val camera: String?) {
        val sizes = HashMap<Long, Long>()
        val dropped: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        var unwatch: () -> Unit = {}
        var island: PhoneIsland? = null
        val look = Runnable { look(this) }
        val away = Runnable { away(this) }
        val giveUp = Runnable { giveUp(this) }
    }

    /**
     * No app hears when another one is closed, but every app hears (without any permission) when a camera is in use and
     * when it no longer is. A scanner may let go of it, too, while you crop a page: so this only takes the PC's pill down,
     * a page still brings it back, and the scan is over only after two minutes without either.
     */
    private fun watchCamera(l: Live): () -> Unit {
        val cameras = l.app.getSystemService(CameraManager::class.java) ?: return {}
        val heard = object : CameraManager.AvailabilityCallback() {
            val busy = HashSet<String>()
            override fun onCameraUnavailable(id: String) {
                busy.add(id)
                worker.removeCallbacks(l.away)
                worker.removeCallbacks(l.giveUp)
            }
            override fun onCameraAvailable(id: String) {
                if (busy.remove(id) && busy.isEmpty()) worker.postDelayed(l.away, 2_500)      // not between two lenses
            }
        }
        return runCatching { cameras.registerAvailabilityCallback(heard, worker); { cameras.unregisterAvailabilityCallback(heard) } }.getOrDefault {}
    }

    private fun away(l: Live) {
        if (live !== l || _pages.value.isNotEmpty()) return
        tell?.invoke(l.id, "away", 0, null)
        worker.postDelayed(l.giveUp, 2 * 60_000L)
    }

    private fun giveUp(l: Live) {
        if (live !== l || _pages.value.isNotEmpty()) return
        tell?.invoke(l.id, "cancelled", 0, null)
        discard(l.app, l.id)
    }

    /** "Cancel" on the PC. */
    fun stopFromPc(context: Context, id: String) {
        if (making == id) return                                // its file is on the way already
        val open = live?.id == id
        if (live == null || open) Notices.nm(context).cancel(Notices.ID_SCAN)
        discard(context, id)
        if (open) Toast.makeText(context, "Your PC cancelled the scan", Toast.LENGTH_SHORT).show()
    }
    @Volatile private var making: String? = null

    /** The phone's camera app. */
    private fun camera(context: Context): String? = context.packageManager
        .resolveActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName?.takeIf { it != "android" }

    fun openCamera(context: Context): Boolean {
        val icon = camera(context)?.let { context.packageManager.getLaunchIntentForPackage(it) }
            ?.takeIf { it.component?.flattenToString()?.contains("camera", ignoreCase = true) == true }     // not a gallery that also has one
        return listOfNotNull(icon, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)).any {
            runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }

    /** From now on (or on from before, if Android closed Island meanwhile) new pictures are this scan's pages. */
    @Synchronized
    fun watch(context: Context, id: String) {
        if (live?.id == id) return
        stop()
        val app = context.applicationContext
        val dir = folder(app, id).apply { mkdirs() }
        val note = File(dir, "from")
        val from = runCatching { note.readText().toLong() }.getOrNull()
            ?: (Gallery.newest(app, 1).firstOrNull()?.id ?: 0L).also { runCatching { note.writeText(it.toString()) } }
        val l = Live(app, id, from, camera(app))
        live = l
        _pages.value = found(dir)
        val gallery = Gallery.watch(app) { worker.removeCallbacks(l.look); worker.postDelayed(l.look, 700) }     // once it is all written
        val cameras = watchCamera(l)
        l.unwatch = { gallery(); cameras() }
        worker.post(l.look)
        worker.postDelayed(l.giveUp, 10 * 60_000L)
    }

    private fun found(dir: File) = dir.listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.nameWithoutExtension.toLongOrNull() ?: 0L }

    private fun look(l: Live) {
        if (live !== l) return
        val dir = folder(l.app, l.id)
        val before = _pages.value.size
        for (p in Gallery.newest(l.app, 60).asReversed()) {
            if (p.id <= l.from || p.id in l.dropped || l.sizes[p.id] == p.size) continue
            if (!ScanPick.takes(p.folder, p.owner, l.camera, p.screenshot, p.fromIsland)) continue
            val file = File(dir, "${p.id}.jpg")
            if (l.sizes[p.id] == null && !file.exists() && found(dir).size >= PdfPages.MAX_PAGES) continue
            val part = File(dir, "part")
            val ok = runCatching {
                l.app.contentResolver.openInputStream(p.uri)!!.use { i -> part.outputStream().use { i.copyTo(it) } }
                photo(part, 64).recycle()
                part.renameTo(file)
            }.getOrDefault(false)
            if (ok) l.sizes[p.id] = p.size
        }
        synchronized(this) {
            if (live !== l) return
            _pages.value = found(dir)
        }
        if (_pages.value.size > before) say(l)
    }

    /** Over the camera: how many pages there are, and the way to send them from right there. */
    private fun say(l: Live) {
        val n = _pages.value.size
        tell?.invoke(l.id, "pages", n, null)
        if (front) return
        val many = "$n page${if (n == 1) "" else "s"}"
        Notices.nm(l.app).notify(Notices.ID_SCAN, Notification.Builder(l.app, Notices.CH_ACTIVITY)
            .setSmallIcon(R.drawable.ic_stat_island)
            .setContentTitle("$many scanned")
            .setContentText("Tap to look at them and send them to your PC")
            .setContentIntent(PendingIntent.getActivity(l.app, 12, intent(l.app, l.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build())
        if (!Prefs(l.app).popupOnHome || !HomeScreen.showCardNow(l.app)) return
        l.island = PhoneIsland(l.app, {}, {}).apply {
            ask("$many scanned", "Scan more, or send now", "$n", listOf(
                "Send to PC" to { sendNow(l) },
                "Look" to { runCatching { l.app.startActivity(intent(l.app, l.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }; Unit }), 9_000)
        }
    }

    private fun sendNow(l: Live) {
        val photos = _pages.value
        if (live !== l || photos.isEmpty()) return
        send(l.app, l.id, photos) { sent ->
            if (sent != null) discard(l.app, l.id)
            else Toast.makeText(l.app, "Island couldn't send the pages", Toast.LENGTH_LONG).show()
        }
    }

    /** Not a page after all. The picture itself stays in the gallery. */
    @Synchronized
    fun drop(file: File) {
        file.nameWithoutExtension.toLongOrNull()?.let { live?.dropped?.add(it) }
        file.delete()
        _pages.value = _pages.value - file
        live?.let { tell?.invoke(it.id, "pages", _pages.value.size, null) }
    }

    @Synchronized
    fun stop() {
        live?.let { it.unwatch(); listOf(it.look, it.away, it.giveUp).forEach(worker::removeCallbacks); it.island?.close(); Notices.nm(it.app).cancel(Notices.ID_SCAN) }
        live = null
        _pages.value = emptyList()
    }

    /** Sent or cancelled: nothing of it is kept here. */
    fun discard(context: Context, id: String) {
        if (live?.id == id) stop()
        folder(context, id).deleteRecursively()                 // the open file stays readable until it is sent
        _over.value = id
    }
    private val _over = MutableStateFlow<String?>(null)
    /** The scan that is over: its screen closes, wherever it was sent from. */
    val over: StateFlow<String?> = _over

    /** Puts the pages into one file and sends it. Answers on the main thread, with null if that failed. */
    fun send(context: Context, id: String, photos: List<File>, done: (SendActivity.Prepared?) -> Unit) {
        val name = name(photos.size)
        making = id
        val main = Handler(Looper.getMainLooper())
        tell?.invoke(id, "making", photos.size, name)
        Thread {
            val item = runCatching {
                val file = File(folder(context, id), "scan")
                make(photos, file)
                val size = file.length()
                ShareHandoff.Item(name, if (photos.size == 1) "image/jpeg" else "application/pdf", size,
                    AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, size))
            }.getOrNull()
            main.post {
                making = null
                if (item == null) return@post done(null)
                val batch = UUID.randomUUID().toString()
                val key = ShareHandoff.put(listOf(item))
                val go = Intent(context, IslandService::class.java).setAction(IslandService.ACTION_SEND)
                    .putExtra(IslandService.EXTRA_BATCH, batch).putExtra(IslandService.EXTRA_SHARE, key)
                // From the island over the camera Island itself isn't in front; its service runs already, so the plain start works.
                val sent = runCatching { context.startForegroundService(go) }.recoverCatching { context.startService(go) }.isSuccess
                if (!sent) ShareHandoff.take(key)?.forEach { it.close() }
                done(if (sent) SendActivity.Prepared(batch, listOf(Outgoing(null, item.name, item.mime, item.size)), 0) else null)
            }
        }.start()
    }
}

/**
 * "Scan" on the PC: opens the phone's own camera app, whole, with its document scanner; every page saved there shows up
 * here and on the island, with "Send to PC". That needs access to the photos. Without it the camera is asked for one
 * photo after the other, which it writes into a file Island made for it. Island itself never uses the camera (and has
 * no permission for it).
 */
class ScanActivity : ComponentActivity() {
    private lateinit var id: String
    private val taken = mutableStateListOf<File>()              // one photo after the other
    private val whole = mutableStateOf(false)                   // the whole camera app: the pages are in Scan.pages
    private val back = mutableStateOf(false)
    private val making = mutableStateOf(false)
    private val sending = mutableStateOf<SendActivity.Prepared?>(null)
    private var next = 0
    private var over = false
    private var left = false
    private val main = Handler(Looper.getMainLooper())
    /** Back from the camera without a page: that was a no. */
    private val nothing = Runnable { if (whole.value && !over && !making.value && sending.value == null && Scan.pages.value.isEmpty()) cancel() else back.value = true }

    private val camera = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = page(next)
        if (result.resultCode == Activity.RESULT_OK && runCatching { Scan.photo(file, 64).recycle() }.isSuccess) {
            taken.add(file)
            next++
        } else {
            file.delete()
        }
        if (taken.isEmpty()) cancel() else Scan.tell?.invoke(id, "pages", taken.size, null)
    }

    private val photos = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        IslandState.pairingChanged()                            // Home shows the newest photos then, too
        if (Gallery.access(this) == Gallery.Access.All) openWhole() else shoot()
    }

    private fun page(n: Int) = File(Scan.folder(this, id), "$n.jpg")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        id = (savedInstanceState?.getString("id") ?: intent?.getStringExtra("id"))?.takeIf { Scan.ID.matches(it) } ?: return finish()
        if (PairStore(this).load() == null) return finish()
        setContent {
            IslandTheme {
                val found by Scan.pages.collectAsStateWithLifecycle()
                val ended by Scan.over.collectAsStateWithLifecycle()
                val s = sending.value
                val pages = if (whole.value) found else taken
                LaunchedEffect(ended) { if (ended == id && s == null && !making.value) { over = true; finish() } }       // sent from the island
                if (s != null) SendSheet(s.batch, s.items, 0) { IslandState.forgetBatch(s.batch); finish() }
                else if (pages.isNotEmpty() || (whole.value && back.value)) ScanSheet(pages, making.value,
                    { if (whole.value) openCamera() else shoot() }, { send(pages.toList()) }, { cancel() }, if (whole.value) Scan::drop else null)
            }
        }
        if (savedInstanceState == null) return begin()
        // The camera needed the memory and Android closed this screen meanwhile: the photos are still there.
        whole.value = savedInstanceState.getBoolean("whole")
        left = true
        if (whole.value) return Scan.watch(this, id)
        next = savedInstanceState.getInt("next")
        taken.addAll((0 until next).map(::page).filter { it.length() > 0 })
    }

    /** The PC asks for another scan while this one is still open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val other = intent.getStringExtra("id")?.takeIf { Scan.ID.matches(it) } ?: return
        if (!::id.isInitialized || other == id || making.value) return
        if (sending.value == null) Scan.discard(this, id)
        id = other
        sending.value = null
        taken.clear()
        next = 0
        over = false
        left = false
        main.removeCallbacks(nothing)
        back.value = false
        whole.value = false
        begin()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::id.isInitialized) { outState.putString("id", id); outState.putInt("next", next); outState.putBoolean("whole", whole.value) }
    }

    override fun onStart() {
        super.onStart()
        if (::id.isInitialized && Scan.over.value == id && sending.value == null && !making.value) { over = true; return finish() }    // sent from the island
        Scan.front = true
        if (!left) return
        if (whole.value && Scan.pages.value.isEmpty()) main.postDelayed(nothing, 1_500)       // a page may just be being saved
        else back.value = true
    }
    override fun onStop() { super.onStop(); Scan.front = false; left = true; main.removeCallbacks(nothing) }

    private fun begin() {
        Scan.sweep(this)
        if (Gallery.access(this) == Gallery.Access.All) openWhole() else photos.launch(Gallery.permissions)
    }

    private fun openWhole() {
        whole.value = true
        if (openCamera()) return
        whole.value = false
        Scan.stop()
        shoot()
    }

    private fun openCamera(): Boolean { Scan.watch(this, id); return Scan.openCamera(this) }      // watches again if it had given up

    private fun shoot() {
        if (taken.size >= PdfPages.MAX_PAGES) return
        val ok = runCatching {
            Scan.folder(this, id).mkdirs()
            page(next).writeBytes(ByteArray(0))
            val uri = ScanProvider.uri(id, next)
            val rights = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
            camera.launch(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri).addFlags(rights)
                .apply { clipData = ClipData.newRawUri("", uri) })
        }.isSuccess
        if (ok) return
        Toast.makeText(this, "Island couldn't open a camera app", Toast.LENGTH_LONG).show()
        if (taken.isEmpty()) cancel()
    }

    private fun send(pages: List<File>) {
        if (making.value || pages.isEmpty()) return
        making.value = true
        Scan.send(this, id, pages) { sent ->
            making.value = false
            if (sent == null) { Toast.makeText(this, "Island couldn't send the pages", Toast.LENGTH_LONG).show(); return@send }
            over = true
            sending.value = sent
            Scan.discard(this, id)
        }
    }

    private fun cancel() {
        if (!over) Scan.tell?.invoke(id, "cancelled", 0, null)
        over = true
        Scan.discard(this, id)
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}

/**
 * The one empty file the camera app may fill: not exported, so only an app holding this scan's one-time grant gets in,
 * and only to a file that is waiting for a photo.
 */
class ScanProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "app.islanddrop.scan"
        fun uri(id: String, n: Int): Uri = Uri.parse("content://$AUTHORITY/$id/$n.jpg")
    }

    private fun file(uri: Uri): File? {
        val s = uri.pathSegments
        if (uri.authority != AUTHORITY || s.size != 2 || !Scan.ID.matches(s[0]) || !Regex("^[0-9]{1,3}\\.jpg$").matches(s[1])) return null
        return File(Scan.folder(context ?: return null, s[0]), s[1]).takeIf { it.isFile }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        ParcelFileDescriptor.open(file(uri) ?: throw java.io.FileNotFoundException("no photo is expected there"), ParcelFileDescriptor.parseMode(mode))

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = file(uri) ?: return null
        val cols = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply { addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else f.name }) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
