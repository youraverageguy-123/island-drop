package app.islanddrop

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import app.islanddrop.core.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.RelayError
import app.islanddrop.ui.IslandApp
import app.islanddrop.ui.IslandTheme
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.security.MessageDigest
import java.util.concurrent.Executors

/** The app: pairing, Home / History / Settings (ui/), and the pickers and system screens they open. */
class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_UPDATE = "update" }

    private val io = Executors.newSingleThreadExecutor()
    lateinit var pairs: PairStore
        private set
    lateinit var prefs: Prefs
        private set

    /** A pairing waiting for the user's confirmation (replacing a pairing, or a link from another app). */
    data class PairPrompt(val link: IslandCrypto.PairLink, val replacing: Boolean, val fromOtherApp: Boolean)
    val pairPrompt = mutableStateOf<PairPrompt?>(null)
    val pairing = mutableStateOf(false)
    /** Whether a pairing is stored (null until read: it's decrypted with the Keystore, off the main thread). */
    val paired = mutableStateOf<Boolean?>(null)
    val relayHost = mutableStateOf("")
    /** A code was just scanned: the screens follow it until the PC is found. */
    val justPaired = mutableStateOf(false)
    /** The scanner isn't there: offer to paste the code's link instead. */
    val pasteLink = mutableStateOf(false)
    // Updates live here, not in the Settings tab, so switching tabs never stops a download.
    /** The sheet about a new version is open (by itself once per version, or from Home's line). */
    val updateSheet = mutableStateOf(false)
    /** What Home still says about it. */
    val updateLine = mutableStateOf(false)
    val updateFailed = mutableStateOf(false)
    val updateStatus = mutableStateOf("")
    val updateDownloading = mutableStateOf(false)
    val updateProgress = mutableFloatStateOf(0f)

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.saveTree = tree
        }
        IslandState.pairingChanged()
    }
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { sendUris(it) }
    private val trayPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) lifecycleScope.launch {
            val bad = withContext(Dispatchers.IO) { SharedTray.add(applicationContext, uris) }
            if (bad > 0) Toast.makeText(this@MainActivity, if (bad == 1) "One of them can't be put on the tray" else "$bad of them can't be put on the tray", Toast.LENGTH_LONG).show()
        }
    }
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { sendUris(it) }
    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // After two refusals Android stops asking and answers "no" at once: send the user to the switch instead.
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
        }
        IslandState.pairingChanged()
    }

    private val photoPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        if (Gallery.access(this) == Gallery.Access.None && answers.isNotEmpty() && !shouldShowRequestPermissionRationale(Gallery.permissions[0])) {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        }
        PcShelf.refresh?.invoke()
        IslandState.pairingChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pairs = PairStore(this)
        prefs = Prefs(this)
        Notices.setup(this)
        // Tapjacking: no control reacts to a tap that passes through another app's overlay.
        window.decorView.filterTouchesWhenObscured = true
        setContent { IslandTheme { IslandApp(this) } }
        refreshPairing()
        if (IslandState.update.value == null) IslandState.update.value = prefs.foundUpdate?.takeIf { Updates.isNewer(it.version, Updater.installedVersion(this)) }
        lifecycleScope.launch { IslandState.update.collect { tellUpdate(it) } }
        // Not again when the phone is turned: then the screen is only rebuilt.
        if (savedInstanceState == null) updateFrom(intent)

        pairFrom(intent)
    }

    /** The app is open already, for example after it was disconnected, and the code was scanned with the camera. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        updateFrom(intent)
        pairFrom(intent)
    }

    /** A pairing link handed to Island by another app (any app can start this activity with one): never paired
     *  silently, the user always confirms. */
    private fun pairFrom(intent: Intent?) {
        intent?.data?.toString()?.let { if (IslandCrypto.parsePairLink(it) != null) pairWith(it, fromOtherApp = true) }
    }

    override fun onResume() {
        super.onResume()
        IslandState.pairingChanged()   // permissions may have changed in Settings
        if (prefs.autoUpdate && prefs.updateCheckDue(hours = 1)) lifecycleScope.launch(Dispatchers.IO) {
            prefs.lastUpdateCheck = System.currentTimeMillis()
            runCatching { Updater(applicationContext).check() }        // nobody asked: no message when there is no connection
        }
    }

    override fun onStart() { super.onStart(); IslandState.onScreen = true }
    override fun onStop() { IslandState.onScreen = false; super.onStop() }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    /** Re-reads the stored pairing off the main thread; starts the connection if there is one. */
    fun refreshPairing() {
        if (io.isShutdown) return
        io.execute {
            val p = pairs.load()
            runOnUiThread {
                paired.value = p != null
                relayHost.value = p?.base?.removePrefix("https://") ?: ""
                if (p != null) IslandService.start(this)
                IslandState.pairingChanged()
            }
        }
    }

    // ── updates ───────────────────────────────────────────────────────────────
    fun checkForUpdate() {
        updateStatus.value = "Checking…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Updater(this@MainActivity).check() } }
            r.onSuccess { updateStatus.value = if (it == null) "You have the latest version." else "" }
                .onFailure { updateStatus.value = "Couldn't check: ${it.message ?: "no connection"}" }
        }
    }

    private fun tellUpdate(found: Updates.Release?) {
        val say = Updates.tell(found, Updater.installedVersion(this), prefs.askedVersion, prefs.closedVersion)
        updateLine.value = say != Updates.Tell.Nothing
        if (say == Updates.Tell.Sheet) updateSheet.value = true
        if (found == null) updateSheet.value = false
    }

    /** The sheet has been seen: from now on only a line on Home, and none after `forGood`. */
    fun updateLater(forGood: Boolean = false) {
        updateSheet.value = false
        val v = IslandState.update.value?.version ?: return
        prefs.askedVersion = v
        if (forGood) prefs.closedVersion = v
        updateLine.value = !forGood && prefs.closedVersion != v
        Notices.nm(this).cancel(Notices.ID_UPDATE)
    }

    /** "Update" on the notification: the sheet, with the download running in it. */
    private fun updateFrom(intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_UPDATE) ?: return
        intent.removeExtra(EXTRA_UPDATE)
        val release = IslandState.update.value ?: return
        if (key != prefs.updateKey) return
        prefs.updateKey = null
        Notices.nm(this).cancel(Notices.ID_UPDATE)
        updateSheet.value = true
        installUpdate(release)
    }

    fun installUpdate(release: Updates.Release) {
        if (updateDownloading.value) return
        prefs.askedVersion = release.version
        updateDownloading.value = true
        updateFailed.value = false
        updateProgress.floatValue = 0f
        updateStatus.value = "Downloading ${release.version}…"
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { Updater(this@MainActivity).download(release) { f -> runOnUiThread { updateProgress.floatValue = f } } }
            }
            updateDownloading.value = false
            r.onSuccess { file ->
                updateStatus.value = "Checked. Android asks you to confirm it."
                updateSheet.value = false
                runCatching { startActivity(Updater(this@MainActivity).installIntent(file)) }
            }.onFailure { updateFailed.value = true; updateStatus.value = "That didn't work: ${it.message ?: "no connection"}" }
        }
    }

    // ── sending ───────────────────────────────────────────────────────────────
    fun pickFiles() = runCatching { filePicker.launch(arrayOf("*/*")) }
    fun pickPhotos() = runCatching {
        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    }
    fun pickForTray() = runCatching { trayPicker.launch(arrayOf("*/*")) }
    fun askForPhotos() { runCatching { photoPermission.launch(Gallery.permissions) } }

    /** Sends one photo that was flicked up; its batch (to follow it), or null if it couldn't be opened. */
    suspend fun sendPhoto(uri: Uri): String? {
        val file = withContext(Dispatchers.IO) { ShareHandoff.open(this@MainActivity, uri) }
        val batch = java.util.UUID.randomUUID().toString()
        val key = file?.let { ShareHandoff.put(listOf(it)) }
        val started = key != null && runCatching {
            startForegroundService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
                .putExtra(IslandService.EXTRA_SHARE, key).putExtra(IslandService.EXTRA_BATCH, batch))
        }.isSuccess
        if (started) return batch
        key?.let(ShareHandoff::take)?.forEach { it.close() }
        Toast.makeText(this, "Island couldn't send that photo", Toast.LENGTH_SHORT).show()
        return null
    }

    fun pasteAndSend() = startActivity(Intent(this, ClipActivity::class.java))

    fun sendText(text: String) {
        if (text.isBlank()) return
        runCatching {
            startForegroundService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
                .putExtra(IslandService.EXTRA_TEXT, text.take(1_000_000)))
        }
    }

    private fun sendUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        // Opened here, while this activity holds the picker's read grant (see SendActivity).
        io.execute {
            val files = uris.filter { ShareHandoff.mayRead(this, it) }.take(200).mapNotNull { ShareHandoff.open(this, it) }
            runOnUiThread {
                if (files.isEmpty()) {
                    Toast.makeText(this, "Island couldn't open those files", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val key = ShareHandoff.put(files)
                val started = runCatching {
                    startForegroundService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
                        .putExtra(IslandService.EXTRA_SHARE, key))
                }.isSuccess
                if (!started) {
                    ShareHandoff.take(key)?.forEach { it.close() }
                    Toast.makeText(this, "Island couldn't start sending", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ── settings ──────────────────────────────────────────────────────────────
    fun chooseFolder() = runCatching { folderPicker.launch(null) }

    fun useDownloads() {
        prefs.saveTree?.let { t ->
            runCatching { contentResolver.releasePersistableUriPermission(t, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        prefs.saveTree = null
        IslandState.pairingChanged()
    }

    fun unpair() {
        startService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_UNPAIR))
        pairs.clear()
        paired.value = false
        justPaired.value = false
        relayHost.value = ""
        IslandState.pairingChanged()
    }

    /** One permission the pop-ups and the connection need: whether it's granted and how to fix it. */
    data class Perm(val title: String, val why: String, val ok: Boolean, val fix: () -> Unit)

    fun permissions(): List<Perm> = listOf(
        Perm("Notifications", "Pop-ups for files from your PC, with Pause and Decline",
            mayNotify() && Notices.nm(this).areNotificationsEnabled()) {
            if (mayNotify()) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            } else {
                notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        Perm("Battery: Unrestricted", "Otherwise Android may cut the connection while the phone sleeps",
            getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            @Suppress("BatteryLife")
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        },
        Perm("Display over other apps", "The island around the camera, and opening links from your PC",
            Settings.canDrawOverlays(this)) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        },
        Perm("Photos", if (Gallery.access(this) == Gallery.Access.Some) "Only the photos you picked. Allow all for new ones to show up"
            else "Your newest photos on Home, to flick to your PC", Gallery.access(this) == Gallery.Access.All) { askForPhotos() },
        Perm("Do not disturb", "So this phone goes quiet while it lies on its face, and comes back as it was", Notices.nm(this).isNotificationPolicyAccessGranted) {
            runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        },
    )

    /** Before Android 13 there is nothing to ask for, only the switch in the system settings. */
    private fun mayNotify() = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** SHA-256 of the certificate this app is signed with (the release key), as shown in About. */
    fun signingFingerprint(): String = runCatching {
        val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = info.signingInfo?.signingCertificateHistory?.lastOrNull() ?: return ""
        MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    // ── pairing ───────────────────────────────────────────────────────────────
    fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> code.rawValue?.let { pairWith(it) } }
            .addOnFailureListener { pasteLink.value = true }
    }

    fun pairWith(text: String, fromOtherApp: Boolean = false) {
        val link = IslandCrypto.parsePairLink(text.trim())
        if (link == null) {
            // The island shows two codes, one after the other, and the first only downloads the app.
            Toast.makeText(this, if (text.contains("/island-drop/releases/")) "That code downloads the app. On the PC, press “I have the app” and scan the next one."
                else "That isn't an Island code. On the PC: right-click the island › Island Drop › Connect phone.", Toast.LENGTH_LONG).show()
            return
        }
        // Android blocks cleartext HTTP for this app anyway; say why instead of failing obscurely.
        if (link.base.isNotEmpty() && !link.base.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(this, "This code uses an insecure http:// relay. Island only connects over https://.", Toast.LENGTH_LONG).show()
            return
        }
        val existing = pairs.load()
        val same = existing != null && existing.base == link.base && existing.pairId == link.pairId && existing.secret == link.secret
        if (same) {                                  // scanned again, to be sure: nothing changes
            justPaired.value = true
            refreshPairing()
            return
        }
        if (fromOtherApp || existing != null) {
            pairPrompt.value = PairPrompt(link, replacing = existing != null, fromOtherApp = fromOtherApp)
            return
        }
        doPair(link)
    }

    fun doPair(link: IslandCrypto.PairLink) {
        pairPrompt.value = null
        pairing.value = true
        io.execute {
            val result = runCatching {
                val p = PairStore.Pairing(link.base, link.pairId, link.secret)
                // With a relay the code can be checked at once. If the relay doesn't answer, the same Wi-Fi may still do.
                if (p.hasRelay) try {
                    p.relay().inbox("phone")
                } catch (e: Exception) {
                    if (e is RelayError && e.status == 401) throw e
                }
                prefs.pcName = null                        // the new PC says its own name when it connects
                IslandState.setLink(IslandState.Link.None)
                if (pairs.load()?.pairId != p.pairId) SharedTray.forget(applicationContext)   // meant for the other PC
                pairs.save(p)
                // The replay list is kept on purpose: clearing it would let the relay replay the last 48 h after
                // a re-pair (noncePrefixes are random per message, so old entries never hurt a new pairing).
                if (p.hasRelay) runCatching { p.relay().hello() }
            }
            runOnUiThread {
                pairing.value = false
                result.onSuccess {
                    justPaired.value = true
                    refreshPairing()
                }.onFailure { e ->
                    val msg = if (e is RelayError && e.status == 401)
                        "The PC doesn't recognise this code. Show a fresh one on the PC." else "Couldn't connect: ${e.message}"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
                IslandState.pairingChanged()
            }
        }
    }
}
