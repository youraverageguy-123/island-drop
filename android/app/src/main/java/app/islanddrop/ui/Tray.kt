package app.islanddrop.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.SharedTray
import app.islanddrop.Stores
import app.islanddrop.core.TrayItem
import app.islanddrop.core.TrayList
import app.islanddrop.core.TrayRow
import kotlinx.coroutines.launch

/** What is on the shared tray, and the history entries of what came over from it. */
@Composable
fun rememberTray(): Pair<List<TrayRow>, SharedTray.Now> {
    val context = LocalContext.current
    LaunchedEffect(Unit) { SharedTray.load(context) }
    val tray by SharedTray.now.collectAsStateWithLifecycle()
    val history by IslandState.history.collectAsStateWithLifecycle()
    val rows = remember(tray, history) {
        val came = Stores.history(context).all().filter { !it.sent && !it.isText && it.uri != null }
        TrayList.rows(tray.pc.orEmpty(), tray.mine) { p ->
            tray.got[p.id]?.takeIf { id -> came.any { it.id == id } } ?: came.firstOrNull { it.size == p.size && it.name.equals(p.name, ignoreCase = true) }?.id
        }
    }
    return rows to tray
}

/** Home's way to the tray. Only there once a PC shares its own, or something waits on it. */
@Composable
fun TrayLine(open: () -> Unit) {
    val (rows, tray) = rememberTray()
    if (tray.pc == null && rows.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(Island.Surface)
        .clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Glyphs.Folder, null, tint = Island.Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text("Shared tray", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(when (rows.size) { 0 -> "Empty"; 1 -> "1 file"; else -> "${rows.size} files" }, color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun TrayScreen(a: MainActivity, close: () -> Unit) {
    val (rows, tray) = rememberTray()
    val transfers by IslandState.transfers.collectAsStateWithLifecycle()
    val pc = a.prefs.pcName ?: "your PC"
    Box(Modifier.fillMaxSize().background(Island.Black)) {
        TabPage("Shared tray", trailing = { IconAction(Icons.Filled.Close, "Close", close, tint = Island.Muted) }) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "say") {
                    Text(when {
                        tray.pc == null -> "$pc isn\u2019t sharing its tray right now. It does on the same Wi-Fi."
                        rows.isEmpty() -> "Nothing on it yet. Drop a file on the island, or add one here."
                        else -> "Tap what you want here."
                    }, color = Island.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp))
                }
                items(rows, key = { (it.pc?.id ?: "") + "/" + (it.mine?.id ?: "") }) { row ->
                    val moving = transfers.values.firstOrNull { !it.outgoing && !it.finished && it.total == row.item.size && it.name == row.item.name }
                    TrayLineItem(row, pc, getting = !row.here && (moving != null || row.pc?.id in tray.asked), part = moving?.fraction ?: 0f, Modifier.animateItem())
                }
            }
        }
        Text("Add", color = Island.OnAccent, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).clip(Island.Pill).background(Island.Accent)
                .clickable(role = Role.Button) { a.pickForTray() }.padding(horizontal = 44.dp, vertical = 17.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrayLineItem(row: TrayRow, pc: String, getting: Boolean, part: Float, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    fun tap() {
        when {
            row.mine != null -> runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(row.mine.uri), row.mine.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { Toast.makeText(context, "Nothing on this phone opens it", Toast.LENGTH_SHORT).show() }
            row.got != null -> scope.launch {
                val entry = Stores.history(context).all().firstOrNull { it.id == row.got }
                // Deleted here meanwhile: fetch it again.
                if (entry == null || !EntryActions.open(context, entry)) row.pc?.let { SharedTray.want(it.id) }
            }
            else -> row.pc?.let { SharedTray.want(it.id) }
        }
    }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Island.Surface)
            .combinedClickable(role = Role.Button, onLongClickLabel = "Take off the tray", onLongClick = { menu = true }, onClick = ::tap)
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // Still only on the PC: a pale picture. Fetched, or the phone's own: in full colour.
            val full by animateFloatAsState(if (row.here) 1f else if (getting) 0.4f + 0.6f * part else 0.4f, label = "full")
            TrayPicture(row, Modifier.size(46.dp).alpha(full))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(row.item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(when {
                    row.both -> "On both"
                    row.pc == null -> "From this phone"
                    getting -> "Getting it"
                    else -> "On $pc"
                }, style = MaterialTheme.typography.bodySmall, color = if (row.both) Island.Green else Island.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(12.dp))
            when {
                row.here -> Box(Modifier.size(22.dp).clip(CircleShape).background(Island.Green), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Check, null, tint = Color(0xFF04210C), modifier = Modifier.size(15.dp))
                }
                getting && part > 0f -> CircularProgressIndicator(progress = { part }, color = Island.Accent, trackColor = Island.Raised, strokeWidth = 3.dp, modifier = Modifier.size(22.dp))
                getting -> CircularProgressIndicator(color = Island.Accent, strokeWidth = 3.dp, modifier = Modifier.size(22.dp))
                else -> Icon(Glyphs.Down, null, tint = Island.Accent, modifier = Modifier.size(24.dp))
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Take off the tray") }, { menu = false; SharedTray.remove(context, row) })
        }
    }
}

@Composable
private fun TrayPicture(row: TrayRow, modifier: Modifier) {
    val item: TrayItem = row.item
    val sent = remember(row.pc?.id) {
        row.pc?.let { SharedTray.thumbs[it.id] }?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }.getOrNull() }
    }
    val own = rememberThumb(row.mine?.uri?.let(Uri::parse)?.takeIf { item.mime.startsWith("image/") || item.mime.startsWith("video/") }, 46.dp)
    val picture = own ?: sent
    val ext = item.name.substringAfterLast('.', "").uppercase().takeIf { it.length in 1..4 }
    Box(modifier.clip(RoundedCornerShape(13.dp)).background(if (ext == "PDF") Color(0xFFC5443B) else Island.Raised), contentAlignment = Alignment.Center) {
        when {
            picture != null -> Image(picture, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            ext != null -> Text(ext, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            else -> Icon(Glyphs.File, null, tint = Island.Muted, modifier = Modifier.size(20.dp))
        }
    }
}
