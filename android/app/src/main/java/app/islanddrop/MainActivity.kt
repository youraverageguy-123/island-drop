package app.islanddrop

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.Relay
import app.islanddrop.core.Updates
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import java.util.concurrent.Executors

/** Pairing, status, where files go, auto-accept, and the permissions the pop-ups need. */
class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var pairs: PairStore
    private lateinit var prefs: Prefs
    private val reqFolder = 11
    private val reqFiles = 12
    private val reqNotify = 13
    private var historyExpanded = false
    private var available: Updates.Release? = null
    private val updating get() = Updater.busy.get()
    private val thumbs = LruCache<String, Bitmap>(40)
    private val noThumb = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        pairs = PairStore(this)
        prefs = Prefs(this)
        Notices.setup(this)

        findViewById<Button>(R.id.scan).setOnClickListener { scan() }
        findViewById<Button>(R.id.paste).setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
            findViewById<EditText>(R.id.link).setText(clip ?: "")
        }
        findViewById<Button>(R.id.pair).setOnClickListener { pairWith(findViewById<EditText>(R.id.link).text.toString()) }
        findViewById<Button>(R.id.send_files).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), reqFiles)
        }
        findViewById<Button>(R.id.send_clip).setOnClickListener { startActivity(Intent(this, ClipActivity::class.java)) }
        findViewById<Button>(R.id.folder).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION), reqFolder)
        }
        findViewById<Button>(R.id.folder_reset).setOnClickListener {
            prefs.saveTree?.let { t -> runCatching { contentResolver.releasePersistableUriPermission(t, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
            prefs.saveTree = null
            refresh()
        }
        findViewById<Switch>(R.id.auto_accept).setOnCheckedChangeListener { _, on -> prefs.autoAccept = on }
        findViewById<Switch>(R.id.popup_home).setOnCheckedChangeListener { _, on -> prefs.popupOnHome = on }
        findViewById<Switch>(R.id.clipboard_sync).setOnCheckedChangeListener { _, on -> prefs.clipboardSync = on }
        findViewById<Switch>(R.id.open_links).setOnCheckedChangeListener { _, on -> prefs.openLinks = on; refresh() }
        findViewById<Switch>(R.id.auto_update).setOnCheckedChangeListener { _, on -> prefs.autoUpdate = on }
        findViewById<Button>(R.id.update).setOnClickListener { available?.let(::installUpdate) ?: checkForUpdate(quiet = false) }
        findViewById<Button>(R.id.perm_notify).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) openAppNotificationSettings()
            else requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotify)
        }
        findViewById<Button>(R.id.perm_battery).setOnClickListener {
            @Suppress("BatteryLife")
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.perm_overlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.perm_usage).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.history_more).setOnClickListener { historyExpanded = !historyExpanded; refreshHistory() }
        findViewById<Button>(R.id.history_clear).setOnClickListener {
            confirm("Clear the list?", "The files stay where they were saved.", "Clear") {
                Stores.history(this).clear()
                refreshHistory()
            }
        }
        findViewById<Button>(R.id.unpair).setOnClickListener {
            startService(Intent(this, IslandService::class.java).setAction(IslandService.ACTION_UNPAIR))
            pairs.clear()
            refresh()
        }

        // Tapjacking: sensitive buttons ignore taps that pass through another app's overlay.
        for (id in intArrayOf(R.id.scan, R.id.paste, R.id.pair, R.id.send_files, R.id.folder, R.id.folder_reset,
                R.id.auto_accept, R.id.popup_home, R.id.perm_notify, R.id.perm_battery, R.id.perm_overlay, R.id.perm_usage,
                R.id.unpair, R.id.history_clear, R.id.history_more, R.id.send_clip, R.id.clipboard_sync, R.id.open_links,
                R.id.auto_update, R.id.update)) {
            findViewById<View>(id).filterTouchesWhenObscured = true
        }

        // A pairing link handed to Island by another app (any app can start this activity with one): never
        // paired silently, the user always confirms.
        intent?.data?.toString()?.let { if (IslandCrypto.parsePairLink(it) != null) pairWith(it, fromOtherApp = true) }
        if (pairs.load() != null) IslandService.start(this)
        findViewById<TextView>(R.id.version).text = "Island ${Updater.installedVersion(this)}"
        if (prefs.autoUpdate && prefs.updateCheckDue()) checkForUpdate(quiet = true)
    }

    // ── updates from GitHub releases ─────────────────────────────────────────
    private fun updateState(text: String, button: String? = null) {
        findViewById<TextView>(R.id.update_state).text = text
        findViewById<Button>(R.id.update).apply {
            this.text = button ?: "Check for updates"
            isEnabled = !updating
        }
    }

    private fun checkForUpdate(quiet: Boolean) {
        if (updating) return
        if (!quiet) updateState("Checking…")
        io.execute {
            val result = runCatching { Updater(this).check() }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                prefs.lastUpdateCheck = System.currentTimeMillis()
                result.onSuccess { release ->
                    available = release
                    when {
                        release != null -> updateState("Version ${release.version} is available.", "Update to ${release.version}")
                        !quiet -> updateState("You have the latest version.")
                    }
                }.onFailure { if (!quiet) updateState("Couldn't check: ${it.message ?: "no connection"}") }
            }
        }
    }

    private fun installUpdate(release: Updates.Release) {
        if (updating) return
        updateState("Downloading ${release.version}…")
        findViewById<Button>(R.id.update).isEnabled = false
        io.execute {
            val result = runCatching {
                Updater(this).download(release) { f ->
                    runOnUiThread { if (!isFinishing) updateState("Downloading ${release.version}… ${(f * 100).toInt()}%") }
                }
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                result.onSuccess { file ->
                    updateState("Checked. Android will ask you to confirm the update.", "Update to ${release.version}")
                    runCatching { startActivity(Updater(this).installIntent(file)) }
                }.onFailure { updateState("Update failed: ${it.message ?: "no connection"}", "Try again") }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        IslandService.listener = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() {
        IslandService.listener = null
        super.onPause()
    }

    private fun refresh() {
        val pairing = pairs.load()
        findViewById<View>(R.id.pair_section).visibility = if (pairing == null) View.VISIBLE else View.GONE
        findViewById<View>(R.id.paired_section).visibility = if (pairing == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.status).text = if (pairing == null) "Not paired yet" else
            "Paired · ${IslandService.status}"
        findViewById<TextView>(R.id.relay).text = pairing?.base?.removePrefix("https://") ?: ""
        findViewById<TextView>(R.id.folder_label).text = "Save files to: ${FileSaver(this).folderLabel()}"
        findViewById<Button>(R.id.folder_reset).visibility = if (prefs.saveTree != null) View.VISIBLE else View.GONE
        findViewById<Switch>(R.id.auto_accept).isChecked = prefs.autoAccept
        findViewById<Switch>(R.id.popup_home).isChecked = prefs.popupOnHome
        findViewById<Switch>(R.id.clipboard_sync).isChecked = prefs.clipboardSync
        findViewById<Switch>(R.id.open_links).isChecked = prefs.openLinks
        findViewById<Switch>(R.id.auto_update).isChecked = prefs.autoUpdate
        findViewById<View>(R.id.open_links_note).visibility =
            if (prefs.openLinks && !Settings.canDrawOverlays(this)) View.VISIBLE else View.GONE

        val notifyOk = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            Notices.nm(this).areNotificationsEnabled()
        val batteryOk = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val overlayOk = Settings.canDrawOverlays(this)
        val usageOk = HomeScreen.hasUsageAccess(this)
        mark(R.id.perm_notify, R.id.perm_notify_state, notifyOk, "Needed for the pop-ups")
        mark(R.id.perm_battery, R.id.perm_battery_state, batteryOk, "Otherwise Android may cut the connection while the phone sleeps")
        mark(R.id.perm_overlay, R.id.perm_overlay_state, overlayOk, "For the small card on the home screen")
        mark(R.id.perm_usage, R.id.perm_usage_state, usageOk, "Lets Island tell the home screen from other apps")
        refreshHistory()
    }

    // ── received from the PC ──────────────────────────────────────────────────
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun refreshHistory() {
        val all = Stores.history(this).all()
        val list = findViewById<LinearLayout>(R.id.history_list)
        list.removeAllViews()
        findViewById<View>(R.id.history_empty).visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.history_clear).visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        for (e in if (historyExpanded) all else all.take(HISTORY_SHORT)) list.addView(historyRow(e))
        findViewById<Button>(R.id.history_more).apply {
            visibility = if (all.size > HISTORY_SHORT) View.VISIBLE else View.GONE
            text = if (historyExpanded) "Show less" else "Show all ${all.size}"
        }
    }

    private fun historyRow(e: ReceivedHistory.Entry): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            val ripple = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            background = ripple.getDrawable(0)
            ripple.recycle()
            filterTouchesWhenObscured = true
        }
        val box = FrameLayout(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF2A2A33.toInt()) }
            clipToOutline = true
        }
        val label = TextView(this).apply {
            text = if (e.isText) "✎" else e.name.substringAfterLast('.', "").uppercase().take(4).ifEmpty { "FILE" }
            setTextColor(getColor(R.color.muted))
            textSize = if (e.isText) 18f else 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE }
        box.addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        row.addView(box, LinearLayout.LayoutParams(dp(44), dp(44)))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        col.addView(TextView(this).apply {
            text = if (e.isText) e.text!!.trim().replace(Regex("\\s+"), " ").take(160) else e.name
            setTextColor(getColor(R.color.text))
            textSize = 15f
            maxLines = 1
            ellipsize = if (e.isText) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MIDDLE
        })
        col.addView(TextView(this).apply {
            text = historySub(e)
            setTextColor(getColor(R.color.muted))
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val uri = e.uri
        if (uri != null && (e.mime.startsWith("image/") || e.mime.startsWith("video/"))) loadThumb(uri, image)
        row.setOnClickListener { openEntry(e) }
        row.setOnLongClickListener { entryMenu(e); true }
        return row
    }

    private fun historySub(e: ReceivedHistory.Entry): String {
        val time = DateUtils.getRelativeTimeSpanString(e.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE).toString()
        if (e.sent) {
            val state = when (e.status) {
                "sending" -> "Sending…"
                "sent" -> "Waiting for the PC"
                "delivered" -> "Delivered ✓"
                "expired" -> "Not picked up"
                "cancelled" -> "Cancelled"
                else -> "Failed"
            }
            return listOfNotNull("↑ To PC · $state", if (e.isText) null else Formatter.formatShortFileSize(this, e.size), time)
                .joinToString(" · ")
        }
        return if (e.isText) "↓ Text from PC · $time"
            else listOfNotNull("↓ " + Formatter.formatShortFileSize(this, e.size), time, e.where).joinToString(" · ")
    }

    private fun loadThumb(uri: Uri, into: ImageView) {
        val key = uri.toString()
        thumbs.get(key)?.let { into.setImageBitmap(it); into.visibility = View.VISIBLE; return }
        if (key in noThumb) return
        into.tag = key
        io.execute {
            val bmp = runCatching { contentResolver.loadThumbnail(uri, Size(dp(88), dp(88)), null) }.getOrNull()
            runOnUiThread {
                if (bmp == null) { noThumb.add(key); return@runOnUiThread }
                thumbs.put(key, bmp)
                if (into.tag == key) { into.setImageBitmap(bmp); into.visibility = View.VISIBLE }
            }
        }
    }

    private fun openEntry(e: ReceivedHistory.Entry) {
        if (e.isText) { copyText(e.text!!); return }
        if (e.sent) { Toast.makeText(this, "Sent from this phone · ${historySub(e)}", Toast.LENGTH_SHORT).show(); return }
        val uri = e.uri ?: return
        val saver = FileSaver(this)
        io.execute {
            val exists = saver.length(uri) >= 0
            runOnUiThread {
                if (!exists) { missing(e); return@runOnUiThread }
                startActivity(OpenActivity.intent(this, uri, e.mime, e.name))   // APKs go to the installer
            }
        }
    }

    private fun missing(e: ReceivedHistory.Entry) {
        confirm("File not found", "${e.name} was moved or deleted.", "Remove from list") {
            Stores.history(this).remove(e.id)
            refreshHistory()
        }
    }

    private fun copyText(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Island", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun entryMenu(e: ReceivedHistory.Entry) {
        val options = mutableListOf<Pair<String, () -> Unit>>()
        val uri = e.uri
        if (e.isText) {
            val text = e.text!!
            options += "Copy" to { copyText(text) }
            val t = text.trim()
            if (Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(t)) options += "Open link" to {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(t))) }
                Unit
            }
            options += "Share" to { shareOut(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)) }
        } else if (uri != null) {
            options += "Open" to { openEntry(e) }
            options += "Share" to {
                shareOut(Intent(Intent.ACTION_SEND).setType(e.mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .apply { clipData = ClipData.newRawUri(e.name, uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
        options += "Remove from list" to { Stores.history(this).remove(e.id); refreshHistory() }
        if (uri != null) options += "Delete file" to {
            confirm("Delete ${e.name}?", "It's deleted from ${e.where ?: "the phone"}. This can't be undone.", "Delete") { deleteFile(e, uri) }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (e.isText) (if (e.sent) "Text sent to PC" else "Text from PC") else e.name)
            .setItems(options.map { it.first }.toTypedArray()) { _, i -> options[i].second() }
            .show()
        dialog.listView?.filterTouchesWhenObscured = true
    }

    private fun shareOut(send: Intent) {
        // Island itself is left out of the list (that would send it straight back to the PC).
        val chooser = Intent.createChooser(send, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, SendActivity::class.java)))
        runCatching { startActivity(chooser) }
    }

    private fun deleteFile(e: ReceivedHistory.Entry, uri: Uri) {
        val saver = FileSaver(this)
        io.execute {
            saver.discard(uri)
            val gone = saver.length(uri) < 0
            runOnUiThread {
                if (gone) {
                    Stores.history(this).remove(e.id)
                    refreshHistory()
                    Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Island can't delete this one. Delete it in My Files.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun confirm(title: String, message: String, yes: String, action: () -> Unit) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
    }

    private fun mark(button: Int, label: Int, ok: Boolean, why: String) {
        findViewById<Button>(button).visibility = if (ok) View.GONE else View.VISIBLE
        findViewById<TextView>(label).text = if (ok) "✓ Allowed" else why
    }

    private fun openAppNotificationSettings() {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { code -> code.rawValue?.let { pairWith(it) } }
            .addOnFailureListener { Toast.makeText(this, "Scanner unavailable: ${it.message}. Paste the link instead.", Toast.LENGTH_LONG).show() }
    }

    private fun pairWith(text: String, fromOtherApp: Boolean = false) {
        val link = IslandCrypto.parsePairLink(text)
        if (link == null) {
            Toast.makeText(this, "That isn't an Island pairing code. On the PC: right-click the island › Island Drop › Pair phone.", Toast.LENGTH_LONG).show()
            return
        }
        // Android blocks cleartext HTTP for this app anyway; say why instead of failing obscurely.
        if (!link.base.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(this, "This pairing code uses an insecure http:// relay. Island only pairs over https://.", Toast.LENGTH_LONG).show()
            return
        }
        val existing = pairs.load()
        val same = existing != null && existing.base == link.base && existing.pairId == link.pairId && existing.secret == link.secret
        if (same) { doPair(link); return }
        if (fromOtherApp || existing != null) {
            val host = Uri.parse(link.base).host ?: link.base
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle(if (existing != null) "Replace the current pairing?" else "Pair with this PC?")
                .setMessage((if (existing != null) "This phone is paired with another PC. " else "") +
                    "Files you share will go to the PC that showed this code, through the relay at $host." +
                    (if (fromOtherApp) "\n\nThis code was handed to Island by another app. Only continue if you just opened it yourself." else ""))
                .setPositiveButton(if (existing != null) "Replace" else "Pair") { _, _ -> doPair(link) }
                .setNegativeButton(if (existing != null) "Keep" else "Cancel", null)
                .show()
            dialog.window?.decorView?.filterTouchesWhenObscured = true
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
            return
        }
        doPair(link)
    }

    private fun doPair(link: IslandCrypto.PairLink) {
        findViewById<TextView>(R.id.status).text = "Pairing…"
        io.execute {
            val result = runCatching {
                val p = PairStore.Pairing(link.base, link.pairId, link.secret)
                val relay = p.relay()
                relay.inbox("phone")         // proves the code is valid (401 otherwise)
                pairs.save(p)
                // The replay list is kept on purpose: clearing it would let the relay replay the last 48 h after
                // a re-pair (noncePrefixes are random per message, so old entries never hurt a new pairing).
                relay.hello()
            }
            runOnUiThread {
                result.onSuccess {
                    Toast.makeText(this, "Paired with your PC", Toast.LENGTH_SHORT).show()
                    IslandService.start(this)
                    if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), reqNotify)
                    }
                }.onFailure { e ->
                    val msg = if (e is app.islanddrop.core.RelayError && e.status == 401)
                        "The PC doesn't recognise this code. Show a fresh one on the PC." else "Pairing failed: ${e.message}"
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
                refresh()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            reqFolder -> data.data?.let { tree ->
                contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                prefs.saveTree = tree
                refresh()
            }
            reqFiles -> {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) }
                data.data?.let { if (it !in uris) uris.add(it) }
                if (uris.isEmpty()) return
                // Opened here, while this activity holds the picker's read grant (see SendActivity).
                io.execute {
                    val files = uris.take(200).mapNotNull { ShareHandoff.open(this, it) }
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
                        if (!started) ShareHandoff.take(key)?.forEach { it.close() }
                        Toast.makeText(this, if (started) "Sending ${files.size} to your PC" else "Island couldn't start sending",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    @Suppress("unused") private fun relayOf(p: PairStore.Pairing): Relay = p.relay()

    private companion object { const val HISTORY_SHORT = 8 }
}
