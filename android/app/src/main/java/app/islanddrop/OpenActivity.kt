package app.islanddrop

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/**
 * Opens a received file (from its notification or the Received list). APKs go straight to Android's
 * installer: that needs Island to be allowed to install apps, so the first time it shows that switch, then
 * carries on by itself. Not exported: only Island's own notifications and screens start it.
 */
class OpenActivity : Activity() {
    companion object {
        private const val APK = "application/vnd.android.package-archive"
        private const val REQ_ALLOW = 1

        fun intent(context: Context, uri: Uri, mime: String, name: String?): Intent =
            Intent(context, OpenActivity::class.java).setDataAndType(uri, mime).putExtra("name", name)

        fun isApk(mime: String?, name: String?) =
            mime == APK || name?.endsWith(".apk", ignoreCase = true) == true
    }

    private lateinit var uri: Uri
    private lateinit var mime: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent?.data ?: return finish()
        mime = intent?.type ?: "application/octet-stream"
        Stores.history(this).all().firstOrNull { it.uri == uri }?.let { Stores.takeBack.used(it.id) }   // opened: it stays
        if (FileSaver(this).length(uri) < 0) {
            Toast.makeText(this, "That file was moved or deleted", Toast.LENGTH_LONG).show()
            return finish()
        }
        if (!isApk(mime, intent?.getStringExtra("name"))) {
            launch(FileSaver(this).viewIntent(uri, mime))
            return finish()
        }
        if (packageManager.canRequestPackageInstalls()) {
            install()
            return finish()
        }
        Toast.makeText(this, "Turn on “Allow from this source” for Island, then go back", Toast.LENGTH_LONG).show()
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")), REQ_ALLOW)
        }.onFailure { finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ALLOW) {
            if (packageManager.canRequestPackageInstalls()) install()
            else Toast.makeText(this, "Island isn't allowed to install apps, so the APK wasn't opened", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun install() {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // Straight to the system installer, not an "Open with" list (file managers also claim APKs).
        val installer = packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { (it.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
                it.activityInfo.packageName.contains("packageinstaller") }
        installer?.let { view.setClassName(it.activityInfo.packageName, it.activityInfo.name) }
        launch(view)
    }

    private fun launch(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "No app on this phone opens this kind of file", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Sends whatever is on the clipboard to the PC: text, or copied files and images. Android lets an app read
 * the clipboard only while it has focus, so this invisible screen reads it the moment it gets focus, hands it
 * to IslandService and closes. Started by the "Paste & send" button and the Quick Settings tile.
 */
class ClipActivity : Activity() {
    private var done = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        if (PairStore(this).load() == null) {
            Toast.makeText(this, "Connect Island to your PC first", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            return finish()
        }
        val clip = runCatching { getSystemService(ClipboardManager::class.java).primaryClip }.getOrNull()
        val files = mutableListOf<ShareHandoff.Item>()
        val texts = mutableListOf<String>()
        if (clip != null) for (i in 0 until minOf(clip.itemCount, 50)) {
            val item = clip.getItemAt(i)
            val uri = item.uri
            if (uri != null && uri.scheme == "content") {
                ShareHandoff.open(this, uri)?.let(files::add)
            } else {
                runCatching { item.coerceToText(this)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }?.let(texts::add)
            }
        }
        val text = texts.joinToString("\n").take(1_000_000)
        if (files.isEmpty() && text.isBlank()) {
            Toast.makeText(this, "The clipboard is empty", Toast.LENGTH_SHORT).show()
            return finish()
        }
        val forward = Intent(this, IslandService::class.java).setAction(IslandService.ACTION_SEND)
        val key = if (files.isNotEmpty()) ShareHandoff.put(files) else null
        key?.let { forward.putExtra(IslandService.EXTRA_SHARE, it) }
        if (text.isNotBlank()) forward.putExtra(IslandService.EXTRA_TEXT, text)
        val started = runCatching { startForegroundService(forward) }.isSuccess
        if (!started) key?.let(ShareHandoff::take)?.forEach { it.close() }
        Toast.makeText(this, when {
            !started -> "Island couldn't start sending"
            files.isNotEmpty() -> "Sending the copied ${if (files.size == 1) "file" else "${files.size} files"} to your PC"
            else -> "Sending the copied text to your PC"
        }, Toast.LENGTH_SHORT).show()
        finish()
    }
}

/** Quick Settings tile: one tap sends the clipboard to the PC. */
class ClipTileService : android.service.quicksettings.TileService() {
    override fun onClick() {
        super.onClick()
        val open = Intent(this, ClipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, open,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(open)
        }
    }
}
