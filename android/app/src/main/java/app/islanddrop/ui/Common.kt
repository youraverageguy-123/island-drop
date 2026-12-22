package app.islanddrop.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.text.format.DateUtils
import android.util.LruCache
import android.util.Size
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.islanddrop.Clip
import app.islanddrop.FileSaver
import app.islanddrop.IslandService
import app.islanddrop.IslandState
import app.islanddrop.OpenActivity
import app.islanddrop.ReceivedHistory
import app.islanddrop.Stores
import app.islanddrop.core.Pretty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ── images ──────────────────────────────────────────────────────────────────
// Thumbnails, by bytes: an eighth of the app's memory at most.
private val thumbs = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt().coerceAtMost(64 shl 20)) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}
private val noThumb = java.util.concurrent.ConcurrentHashMap<String, Long>()   // failed loads, retried after a minute

/** A thumbnail of an image or video for a box of `size`, loaded off the main thread and cached; null until ready. */
@Composable
fun rememberThumb(uri: Uri?, size: Dp): ImageBitmap? {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceIn(64, 1024).let { (it + 63) / 64 * 64 }
    val key = "$uri@$px"
    val state by produceState(initialValue = if (uri == null) null else thumbs.get(key), key) {
        if (uri == null || value != null) return@produceState
        val failedAt = noThumb[key]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 60_000) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(px, px), null).asImageBitmap() }.getOrNull()
        }?.also { thumbs.put(key, it); noThumb.remove(key) } ?: run { noThumb[key] = System.currentTimeMillis(); null }
    }
    return state
}

/**
 * Compose dialogs draw in a window of their own, which the activity's tapjacking guard doesn't cover: call this
 * inside every dialog so its buttons ignore taps that pass through another app's overlay.
 */
@Composable
fun ObscuredTouchGuard() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        view.rootView.filterTouchesWhenObscured = true
        view.filterTouchesWhenObscured = true
        onDispose {}
    }
}

/** Bottom padding for a tab's list: clears the floating nav pill and the system navigation bar. */
@Composable
fun bottomClearance(): Dp = 92.dp + androidx.compose.foundation.layout.WindowInsets.navigationBars
    .asPaddingValues().calculateBottomPadding()

/** A large preview for the detail sheet: the image itself, scaled to at most `maxPx`; videos use a thumbnail. */
@Composable
fun rememberPreview(uri: Uri?, mime: String, maxPx: Int = 1600): ImageBitmap? {
    val context = LocalContext.current
    val state by produceState<ImageBitmap?>(initialValue = null, uri, mime) {
        if (uri == null) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (mime.startsWith("image/")) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        val scale = minOf(1f, maxPx.toFloat() / maxOf(w, h))
                        if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }.asImageBitmap()
                } else {
                    context.contentResolver.loadThumbnail(uri, Size(maxPx, maxPx), null).asImageBitmap()
                }
            }.getOrNull()
        }
    }
    return state
}

// ── entries ─────────────────────────────────────────────────────────────────
val ReceivedHistory.Entry.isVisual: Boolean get() = !isText && (mime.startsWith("image/") || mime.startsWith("video/"))
val ReceivedHistory.Entry.ext: String get() = name.substringAfterLast('.', "").uppercase().take(4).ifEmpty { "FILE" }
val ReceivedHistory.Entry.title: String get() =
    if (isText) text!!.trim().replace(Regex("\\s+"), " ").take(160) else name

fun ago(at: Long): String = DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
    DateUtils.FORMAT_ABBREV_RELATIVE).toString()

fun sentState(e: ReceivedHistory.Entry): String = when (e.status) {
    "sending" -> "Sending…"
    "waiting" -> "Sends when your PC is back"
    "sent" -> "Waiting for the PC"
    "delivered" -> "Delivered ✓"
    "expired" -> "Not picked up"
    "cancelled" -> "Cancelled"
    "taken" -> "Taken back"
    else -> "Failed"
}

fun subline(e: ReceivedHistory.Entry): String = if (e.sent) {
    listOfNotNull("To PC", sentState(e), if (e.isText) null else Pretty.bytes(e.size), ago(e.at)).joinToString(" · ")
} else {
    listOfNotNull(if (e.isText) "Text from PC" else Pretty.bytes(e.size), ago(e.at), e.where).joinToString(" · ")
}

/** The PC would still give this back. Goes to false by itself when the time is over. */
@Composable
fun canTakeBack(e: ReceivedHistory.Entry): Boolean {
    val open by Stores.sentBack.open.collectAsStateWithLifecycle()
    val until = open[e.id] ?: return false
    val still by produceState(until > System.currentTimeMillis(), until) {
        value = until > System.currentTimeMillis()
        delay((until - System.currentTimeMillis()).coerceAtLeast(0L))
        value = false
    }
    return still
}

/** Beside a sent file, where a received one has "Copy". */
@Composable
fun TakeBackButton(e: ReceivedHistory.Entry) {
    val context = LocalContext.current
    Text("Take back", color = Island.Text, style = MaterialTheme.typography.labelLarge, maxLines = 1,
        modifier = Modifier.clip(Island.Pill).background(Island.Raised2)
            .clickable(role = Role.Button) { EntryActions.takeBack(context, e) }.padding(horizontal = 14.dp, vertical = 9.dp))
}

/** What the screens do with an entry. Blocking checks run off the main thread. */
object EntryActions {
    fun takeBack(context: Context, e: ReceivedHistory.Entry) = IslandService.control(context, IslandService.ACTION_TAKE_BACK, e.id)

    fun copy(context: Context, e: ReceivedHistory.Entry) {
        if (!Clip.copy(context, e)) Toast.makeText(context, "Sent files stay with the app you sent them from", Toast.LENGTH_SHORT).show()
    }

    fun share(context: Context, e: ReceivedHistory.Entry) {
        runCatching { context.startActivity(Clip.shareIntent(context, e)) }
    }

    suspend fun open(context: Context, e: ReceivedHistory.Entry): Boolean {
        val text = e.text
        if (text != null) {
            val t = text.trim()
            if (Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(t)) {
                runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(t))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE)) }
            } else {
                Clip.copyText(context, text)
            }
            return true
        }
        val uri = e.uri ?: return false
        val exists = withContext(Dispatchers.IO) { FileSaver(context).length(uri) >= 0 }
        if (!exists) return false
        runCatching { context.startActivity(OpenActivity.intent(context, uri, e.mime, e.name)) }
        return true
    }

    /** Deletes the saved file (and the entry). False if Island can't delete it. */
    suspend fun deleteFile(context: Context, e: ReceivedHistory.Entry): Boolean {
        val uri = e.uri ?: return false
        val gone = withContext(Dispatchers.IO) {
            val saver = FileSaver(context)
            saver.discard(uri)
            saver.length(uri) < 0
        }
        if (gone) Stores.history(context).remove(e.id)
        return gone
    }

    fun remove(context: Context, e: ReceivedHistory.Entry) = Stores.history(context).remove(e.id)

    fun restore(context: Context, e: ReceivedHistory.Entry) = Stores.history(context).restore(e)
}

// ── building blocks ─────────────────────────────────────────────────────────
@Composable
fun IslandCard(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(18.dp),
               content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(Island.Card)
            .background(Island.Surface)
            .border(1.dp, Island.Stroke.copy(alpha = 0.6f), Island.Card)
            .padding(padding),
        content = content,
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = Island.Muted,
        modifier = modifier.padding(start = 6.dp, bottom = 8.dp, top = 4.dp))
}

@Composable
fun PillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = true,
               icon: ImageVector? = null, color: Color = Color.Unspecified, enabled: Boolean = true) {
    val bg = if (primary) Island.Accent else Island.Raised2
    val fg = if (color != Color.Unspecified) color else if (primary) Island.OnAccent else Island.Text
    Row(
        modifier
            .clip(Island.Pill)
            .background(if (enabled) bg else bg.copy(alpha = 0.4f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = fg, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** The square on the left of a row: a thumbnail for images and videos, else the file type or a text mark. */
@Composable
fun EntryThumb(e: ReceivedHistory.Entry, size: Dp, modifier: Modifier = Modifier, corner: Dp = 14.dp) {
    val thumb = if (e.isVisual) rememberThumb(e.uri, size) else null
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(Island.Raised),
        contentAlignment = Alignment.Center,
    ) {
        when {
            thumb != null -> androidx.compose.foundation.Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            e.isText -> Icon(Glyphs.TextFields, null, tint = Island.Muted, modifier = Modifier.size(size * 0.42f))
            e.isVisual -> Icon(Glyphs.Image, null, tint = Island.Muted, modifier = Modifier.size(size * 0.42f))
            else -> Text(e.ext, style = MaterialTheme.typography.labelSmall, color = Island.Muted)
        }
        // Direction badge: sent (up) or received (down).
        Box(
            Modifier.align(Alignment.BottomEnd).padding(3.dp).size(16.dp).clip(CircleShape)
                .background(Island.Black.copy(alpha = 0.75f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (e.sent) Glyphs.Up else Glyphs.Down, null, tint = if (e.sent) Island.Accent else Island.Green,
                modifier = Modifier.size(11.dp))
        }
    }
}

@Composable
fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Island.Text) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = tint) }
}

/** One transfer in progress: name, bar, "42% · 4.2 MB/s · 12 s left", and its controls. */
@Composable
fun TransferRow(t: IslandState.Transfer) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Island.Raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (t.outgoing) Glyphs.Up else Glyphs.Down, null, tint = if (t.outgoing) Island.Accent else Island.Green,
                modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(t.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { t.fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(Island.Pill),
                color = when (t.phase) {
                    IslandState.Phase.Failed, IslandState.Phase.Cancelled -> Island.Red
                    IslandState.Phase.Done -> Island.Green
                    else -> Island.Accent
                },
                trackColor = Island.Raised2,
                drawStopIndicator = {},
                gapSize = 0.dp,
            )
            Spacer(Modifier.height(5.dp))
            Text(transferLine(t), style = MaterialTheme.typography.bodySmall, color = Island.Muted, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        if (!t.finished) {
            if (!t.outgoing) {
                val paused = t.phase == IslandState.Phase.Paused
                IconButton(onClick = {
                    IslandService.control(context, if (paused) IslandService.ACTION_RESUME else IslandService.ACTION_PAUSE, t.key)
                }) { Icon(if (paused) Icons.Filled.PlayArrow else Glyphs.Pause, if (paused) "Resume" else "Pause", tint = Island.Text) }
            }
            IconButton(onClick = {
                IslandService.control(context, if (t.outgoing) IslandService.ACTION_CANCEL_SEND else IslandService.ACTION_DECLINE, t.key)
            }) { Icon(Icons.Filled.Close, if (t.outgoing) "Cancel" else "Decline", tint = Island.Red) }
        }
    }
}

fun transferLine(t: IslandState.Transfer): String = when (t.phase) {
    IslandState.Phase.Done -> if (t.outgoing) "Sent ✓" else "Saved ✓"
    IslandState.Phase.Failed -> t.message ?: "Failed"
    IslandState.Phase.Cancelled -> if (t.outgoing) "Cancelled" else "Declined"
    IslandState.Phase.Paused -> "Paused · ${Pretty.bytes(t.done)} of ${Pretty.bytes(t.total)}"
    IslandState.Phase.Waiting -> t.message ?: "${(t.fraction * 100).toInt()}% · waiting for the PC to catch up"
    IslandState.Phase.Running -> listOf("${(t.fraction * 100).toInt()}% of ${Pretty.bytes(t.total)}",
        Pretty.progressLine(t.bytesPerSec, t.secondsLeft)).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Island.Muted)
        }
        androidx.compose.material3.Switch(
            checked = checked, onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedTrackColor = Island.Accent, checkedThumbColor = Island.OnAccent,
                uncheckedTrackColor = Island.Raised2, uncheckedThumbColor = Island.Muted, uncheckedBorderColor = Island.Stroke,
            ),
        )
    }
}

@Composable
fun Bold(text: String) = Text(text, fontWeight = FontWeight.Bold)
