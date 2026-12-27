package app.islanddrop

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.islanddrop.core.IslandCrypto
import app.islanddrop.core.Relay
import app.islanddrop.core.SeenList
import app.islanddrop.core.Updates
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The pairing: pair id, secret, and a relay URL or "" (same Wi-Fi only). Encrypted with a non-exportable Android Keystore key. */
class PairStore(context: Context) {
    data class Pairing(val base: String, val pairId: String, val secret: String) {
        val keys: IslandCrypto.Keys by lazy { IslandCrypto.derive(secret) }
        val hasRelay get() = base.isNotEmpty()
        fun relay() = Relay(base, pairId, keys.authToken)
    }

    private val prefs = context.getSharedPreferences("pair", Context.MODE_PRIVATE)
    private val alias = "island-pair"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    fun load(): Pairing? {
        val blob = prefs.getString("blob", null) ?: return null
        return runCatching {
            val raw = IslandCrypto.unb64u(blob)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            val lines = String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8).split('\n')
            if (lines.size < 4 || lines[0] != "IDP1") null else Pairing(lines[1], lines[2], lines[3])
        }.getOrNull()
    }

    fun save(p: Pairing) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal("IDP1\n${p.base}\n${p.pairId}\n${p.secret}\n".toByteArray(Charsets.UTF_8))
        prefs.edit().putString("blob", IslandCrypto.b64u(c.iv + ct)).apply()
    }

    fun clear() = prefs.edit().clear().apply()
}

/** User settings. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Receive files from the PC without asking (Pause / Decline still offered). */
    var autoAccept: Boolean
        get() = p.getBoolean("autoAccept", true)
        set(v) = p.edit().putBoolean("autoAccept", v).apply()

    /** What the PC calls itself, from the last time it connected. */
    var pcName: String?
        get() = p.getString("pcName", null)
        set(v) = p.edit().putString("pcName", v).apply()

    /** Quiet while it lies on its face (needs "Do not disturb" access). */
    var faceQuiet: Boolean
        get() = p.getBoolean("faceQuiet", false)
        set(v) = p.edit().putBoolean("faceQuiet", v).apply()

    /** Show the island around the camera (needs "Display over other apps"). */
    var popupOnHome: Boolean
        get() = p.getBoolean("popupOnHome", true)
        set(v) = p.edit().putBoolean("popupOnHome", v).apply()

    /**
     * Put text the PC sends with automatic clipboard sync on this phone's clipboard. Off until the user turns it on
     * here too: the PC's own switch alone can't be the opt-in (whatever controls the PC controls that switch).
     */
    var clipboardSync: Boolean
        get() = p.getBoolean("clipboardSync", false)
        set(v) = p.edit().putBoolean("clipboardSync", v).apply()

    /** The PC clock time ("t") of the newest synced clipboard text applied: an older or replayed one is ignored. */
    var lastClipboardT: Long
        get() = p.getLong("lastClipboardT", 0L)
        set(v) = p.edit().putLong("lastClipboardT", v).apply()

    /** Open a link from the PC in the browser straight away (needs "Display over other apps" in the background). */
    /** The newest photos on the PC's Phone page. Only does something once photo access was given. */
    var shelf: Boolean
        get() = p.getBoolean("shelf", true)
        set(v) = p.edit().putBoolean("shelf", v).apply()

    var openLinks: Boolean
        get() = p.getBoolean("openLinks", false)
        set(v) = p.edit().putBoolean("openLinks", v).apply()

    /** Put images received from the PC on the clipboard as they arrive, ready to paste. */
    var autoCopyImages: Boolean
        get() = p.getBoolean("autoCopyImages", true)
        set(v) = p.edit().putBoolean("autoCopyImages", v).apply()

    /** The first connection has been walked through once. */
    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()

    /** Permission tips on Home the user closed (their titles). Settings still lists them all. */
    var closedTips: Set<String>
        get() = p.getStringSet("closedTips", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("closedTips", v).apply()

    /** History shows images as a grid. */
    var historyGrid: Boolean
        get() = p.getBoolean("historyGrid", false)
        set(v) = p.edit().putBoolean("historyGrid", v).apply()

    /** Look for a newer Island on GitHub a few times a day, and say so. */
    var autoUpdate: Boolean
        get() = p.getBoolean("autoUpdate", true)
        set(v) = p.edit().putBoolean("autoUpdate", v).apply()

    var lastUpdateCheck: Long
        get() = p.getLong("lastUpdateCheck", 0L)
        set(v) = p.edit().putLong("lastUpdateCheck", v).apply()

    /** The last automatic look at GitHub is longer ago than this (a clock set back counts as due). */
    fun updateCheckDue(hours: Int = 6): Boolean = System.currentTimeMillis() - lastUpdateCheck !in 0 until hours * 3600_000L

    /** The newer Island that was found last: known again at once when the app opens, without asking GitHub. */
    var foundUpdate: Updates.Release?
        get() = p.getString("foundUpdate", null)?.let(Updates::parseManifest)
        set(v) = p.edit().putString("foundUpdate", v?.let(Updates::writeManifest)).apply()

    /** The version the sheet has asked about, and the version whose line on Home was closed. */
    var askedVersion: String?
        get() = p.getString("askedVersion", null)
        set(v) = p.edit().putString("askedVersion", v).apply()
    var closedVersion: String?
        get() = p.getString("closedVersion", null)
        set(v) = p.edit().putString("closedVersion", v).apply()

    /** Known only to the notification's own "Update" button: no other app can start the download. */
    var updateKey: String?
        get() = p.getString("updateKey", null)
        set(v) = p.edit().putString("updateKey", v).apply()

    /** The version the "update available" notification was last shown for (shown once per version). */
    var notifiedVersion: String?
        get() = p.getString("notifiedVersion", null)
        set(v) = p.edit().putString("notifiedVersion", v).apply()

    /** A folder picked with the system picker (SAF tree URI); null = Downloads/Island. */
    var saveTree: Uri?
        get() = p.getString("saveTree", null)?.let(Uri::parse)
        set(v) = p.edit().putString("saveTree", v?.toString()).apply()

    // Interrupted receives, to resume where they stopped: id -> "uri|partsDone".
    fun resumeOf(id: String): Pair<Uri, Int>? {
        val v = p.getString("resume:$id", null) ?: return null
        val bar = v.lastIndexOf('|')
        return if (bar < 0) null else Uri.parse(v.substring(0, bar)) to (v.substring(bar + 1).toIntOrNull() ?: return null)
    }

    fun setResume(id: String, uri: Uri, partsDone: Int) = p.edit().putString("resume:$id", "$uri|$partsDone").apply()
    fun clearResume(id: String) = p.edit().remove("resume:$id").apply()
    fun allResumeIds(): List<String> = p.all.keys.filter { it.startsWith("resume:") }.map { it.removePrefix("resume:") }
}

/**
 * What arrived from the PC and what this phone sent to it, newest first. Kept in Island's private storage;
 * removing an entry never touches the file itself.
 */
class ReceivedHistory(private val file: File) {
    /**
     * dir: "in" (from the PC) or "out" (sent to the PC). For "out", status is sending → sent (on the relay,
     * waiting for the PC) → delivered (the PC took it), waiting (kept on this phone until the PC is on the same
     * Wi-Fi), or expired / failed / cancelled; msgId is the relay's id.
     */
    data class Entry(
        val id: String, val name: String, val size: Long, val mime: String, val at: Long,
        val uri: Uri?, val where: String?, val text: String?,
        val dir: String = "in", val status: String? = null, val msgId: String? = null,
    ) {
        val isText get() = text != null
        val sent get() = dir == "out"
        /** Not at the PC or the relay yet. */
        val onItsWay get() = sent && (status == "sending" || status == "waiting")
    }

    @Synchronized
    fun update(id: String, change: (Entry) -> Entry) {
        val list = load()
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) { list[i] = change(list[i]); save(list) }
    }

    private var cache: MutableList<Entry>? = null

    @Synchronized
    fun all(): List<Entry> = load().toList()

    @Synchronized
    fun add(e: Entry) {
        val list = load()
        list.removeAll { it.id == e.id }
        list.add(0, e)
        while (list.size > MAX) list.removeAt(list.size - 1)
        save(list)
    }

    @Synchronized
    fun remove(id: String) { val list = load(); if (list.removeAll { it.id == id }) save(list) }

    @Synchronized
    fun removeAll(ids: Set<String>) { val list = load(); if (list.removeAll { it.id in ids }) save(list) }

    /** Takes these off the list and says which ones were on it, for Undo. */
    @Synchronized
    fun take(ids: Set<String>): List<Entry> { val gone = load().filter { it.id in ids }; removeAll(ids); return gone }

    /** Puts removed entries back where they were (newest first, by time), for Undo. */
    @Synchronized
    fun restore(items: List<Entry>) = save(app.islanddrop.core.PutBack.into(load(), items, { it.id }, { it.at }).take(MAX).toMutableList())

    private fun load(): MutableList<Entry> {
        cache?.let { return it }
        val list = mutableListOf<Entry>()
        runCatching {
            if (file.exists()) {
                val arr = org.json.JSONArray(file.readText())
                for (i in 0 until minOf(arr.length(), MAX)) {
                    val o = arr.getJSONObject(i)
                    list.add(Entry(
                        o.getString("id"), o.getString("name"), o.optLong("size"), o.optString("mime"), o.optLong("at"),
                        o.optString("uri").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                        o.optString("where").takeIf { it.isNotEmpty() },
                        if (o.has("text")) o.getString("text") else null,
                        o.optString("dir").ifEmpty { "in" },
                        o.optString("status").takeIf { it.isNotEmpty() },
                        o.optString("msgId").takeIf { it.isNotEmpty() }))
                }
            }
        }
        cache = list
        return list
    }

    // The list is up to 300 entries with texts of up to 64 KB: it's written on one background thread (latest wins),
    // never on the caller's (often the UI) thread. The cache is the truth in the meantime.
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val pending = java.util.concurrent.atomic.AtomicReference<List<Entry>?>(null)

    private fun save(list: MutableList<Entry>) {
        cache = list
        IslandState.historyChanged()
        if (pending.getAndSet(list.toList()) == null) {
            writer.execute { pending.getAndSet(null)?.let { write(it) } }
        }
    }

    private fun write(list: List<Entry>) {
        val arr = org.json.JSONArray()
        for (e in list) arr.put(org.json.JSONObject().apply {
            put("id", e.id); put("name", e.name); put("size", e.size); put("mime", e.mime); put("at", e.at)
            e.uri?.let { put("uri", it.toString()) }
            e.where?.let { put("where", it) }
            e.text?.let { put("text", it) }
            if (e.sent) put("dir", "out")
            e.status?.let { put("status", it) }
            e.msgId?.let { put("msgId", it) }
        })
        // Written whole to a temp file and renamed, so a crash mid-write never loses the list.
        runCatching {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        const val MAX = 300
        const val TEXT_MAX = 65_536      // characters of a received text kept in the list
    }
}

object Stores {
    /** Files from the PC that it may still take back. */
    val takeBack = app.islanddrop.core.TakeBack<ReceiveUi>()

    /** Files for the PC that it would still give back. */
    val sentBack = app.islanddrop.core.SentBack()

    @Volatile private var historyList: ReceivedHistory? = null

    fun history(context: Context): ReceivedHistory = historyList ?: synchronized(this) {
        historyList ?: ReceivedHistory(File(context.applicationContext.filesDir, "history.json")).also { historyList = it }
    }

    // One instance per process: each SeenList caches the file and rewrites it whole on add(), so separate
    // instances would overwrite each other's entries (and make those messages replayable).
    @Volatile private var seenList: SeenList? = null

    fun seen(context: Context): SeenList = seenList ?: synchronized(this) {
        seenList ?: SeenList(File(context.applicationContext.filesDir, "seen.txt")).also { seenList = it }
    }
}
