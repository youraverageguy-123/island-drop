package app.islanddrop.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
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
import app.islanddrop.core.RemoveWords
import app.islanddrop.core.TrayItem
import app.islanddrop.core.TrayList
import app.islanddrop.core.TrayRow
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What is on the shared tray (what Undo can still bring back too: Now.isAway), and the history entries of what came over from it. */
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
private val TrayRow.key get() = (pc?.id ?: "") + "/" + (mine?.id ?: "")

/** Home's way to the tray. Only there once a PC shares its own, or something waits on it. */
@Composable
fun TrayLine(open: () -> Unit) {
    val (all, tray) = rememberTray()
    val rows = all.filter { !tray.isAway(it) }
    if (tray.pc == null && rows.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(22.dp)).background(Island.Surface)
        .clickable(role = Role.Button, onClick = open).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Glyphs.Folder, null, tint = Island.Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text("Shared tray", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text(when (rows.size) { 0 -> "Empty"; 1 -> "1 file"; else -> "${rows.size} files" }, color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A picture on its way into the bin, or back out of it. */
private data class Flight(val key: String, val row: TrayRow, val back: Boolean, val order: Int)

@Composable
fun TrayScreen(a: MainActivity, close: () -> Unit) {
    val (all, tray) = rememberTray()
    val transfers by IslandState.transfers.collectAsStateWithLifecycle()
    val removed by SharedTray.undo.now.collectAsStateWithLifecycle()
    val pc = a.prefs.pcName ?: "your PC"
    val lives = rememberCoroutineScope().let { remember { RowLives(it) } }
    val rows = all.filter { !tray.isAway(it) || lives.leaving(it.key) }          // what is leaving is drawn until it is out
    val onIt = all.filter { !tray.isAway(it) }
    val listState = rememberLazyListState()
    val places = remember { mutableStateMapOf<String, Offset>() }                // where each row's picture is
    var bin by remember { mutableStateOf<Offset?>(null) }
    var flights by remember { mutableStateOf(emptyList<Flight>()) }
    var binned by remember { mutableStateOf(false) }                              // the bin was used: Undo brings things out of it
    LaunchedEffect(flights) { if (flights.isNotEmpty()) { delay(560L + 70 * flights.maxOf { it.order }); flights = emptyList() } }

    fun takeOne(row: TrayRow, move: RowMove) {
        if (SharedTray.now.value.isAway(row)) return                             // as it is now: a swipe remembers an older tray
        if (removed == null) binned = false
        lives.start(listOf(row.key), move, leaving = true)
        SharedTray.takeOff(a, listOf(row), Undos.time(a))
    }
    fun takeAll() {
        if (onIt.isEmpty()) return
        binned = true
        val seen = listState.layoutInfo.visibleItemsInfo.map { it.key }.toSet()
        val flying = onIt.filter { it.key in seen }.reversed()
        flights = flying.mapIndexed { i, r -> Flight(r.key, r, false, i.coerceAtMost(10)) }
        lives.start(flying.map { it.key }, RowMove.Fade, leaving = true)
        SharedTray.takeOff(a, onIt, Undos.time(a))
    }
    fun undo() {
        val back = SharedTray.putBack()
        val keys = all.map { it.key }.filter { k -> back.any { it.key == k } }
        if (!binned) return lives.start(keys, RowMove.Slide, leaving = false)
        for (k in keys) places.remove(k)
        flights = keys.mapIndexed { i, k -> Flight(k, back.first { it.key == k }, true, i.coerceAtMost(10)) }
        lives.start(keys, RowMove.Fade, leaving = false)
    }

    Box(Modifier.fillMaxSize().background(Island.Black)) {
        TabPage("Shared tray", trailing = {
            val hot = flights.any { !it.back }
            val shade by animateFloatAsState(if (onIt.isEmpty() && !hot) 0.35f else 1f, label = "bin")
            Box(Modifier.alpha(shade).onGloballyPositioned { bin = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f) }
                .clip(CircleShape).background(if (hot) Color(0xFF3A1614) else Color.Transparent)) {
                IconButton(::takeAll, enabled = onIt.isNotEmpty()) { Icon(Icons.Filled.Delete, "Take everything off the tray", tint = if (hot) Island.Red else Island.Text) }
            }
            IconAction(Icons.Filled.Close, "Close", close, tint = Island.Muted)
        }) {
            LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = if (removed == null) 112.dp else 172.dp)) {
                item(key = "say") {
                    Text(when {
                        tray.pc == null -> "$pc isn\u2019t sharing its tray right now. It does on the same Wi-Fi."
                        rows.isEmpty() -> "Nothing on it. Drop a file on the island, or add one here."
                        else -> "Tap what you want here, or swipe it off the tray."
                    }, color = Island.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 16.dp))
                }
                items(rows, key = { it.key }) { row ->
                    val life = lives.now[row.key]
                    val now by rememberUpdatedState(row)
                    val moving = transfers.values.firstOrNull { !it.outgoing && !it.finished && it.total == row.item.size && it.name == row.item.name }
                    val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                        if (v == SwipeToDismissBoxValue.EndToStart) takeOne(now, RowMove.Shut)
                        v == SwipeToDismissBoxValue.EndToStart
                    }, positionalThreshold = { it * 0.35f })
                    // Brought back by Undo: its saved swipe goes back to its place too.
                    LaunchedEffect(row.key, life == null || life.leaving) {
                        if (life?.leaving != true && swipe.currentValue != SwipeToDismissBoxValue.Settled) swipe.snapTo(SwipeToDismissBoxValue.Settled)
                    }
                    SwipeToDismissBox(swipe, enableDismissFromStartToEnd = false,
                        backgroundContent = {
                            if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart)
                                SwipeSays("Off the tray", Icons.Filled.Delete, Island.Red, Island.Text, Arrangement.End, TrayShape, Modifier.padding(bottom = 8.dp))
                        },
                        modifier = Modifier.listMoves(this, lives).rowLife(life, TrayShape)) {
                        TrayLineItem(row, pc, getting = !row.here && (moving != null || row.pc?.id in tray.asked), part = moving?.fraction ?: 0f,
                            Modifier.padding(bottom = 8.dp), place = { places[row.key] = it }, off = { takeOne(row, RowMove.Slide) })
                    }
                }
            }
        }
        for (f in flights) key(f) { Flying(f, { places[f.key] }, { bin }) }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            UndoPill(removed, { items -> RemoveWords.offTray(items.map { it.item.name }) }, ::undo, Modifier.padding(bottom = 16.dp))
            Text("Add", color = Island.OnAccent, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(Island.Pill).background(Island.Accent)
                    .clickable(role = Role.Button) { a.pickForTray() }.padding(horizontal = 44.dp, vertical = 17.dp))
        }
    }
}
private val TrayShape = RoundedCornerShape(22.dp)

@Composable
private fun Flying(f: Flight, place: () -> Offset?, bin: () -> Offset?) {
    val k = remember { Animatable(if (f.back) 1f else 0f) }                       // 1: in the bin
    LaunchedEffect(Unit) {
        if (f.back) k.animateTo(0f, tween(420, 50 + 60 * f.order, EaseOutCubic)) else k.animateTo(1f, tween(420, 70 * f.order, FastOutSlowInEasing))
    }
    TrayPicture(f.row, Modifier.size(46.dp).graphicsLayer {
        val from = place()
        val to = bin()
        val v = k.value
        val rest = if (f.row.here) 1f else 0.4f                                  // as its row shows it
        alpha = if (from == null || to == null) 0f else (rest + (1f - rest) * (v / 0.3f).coerceAtMost(1f)) * (1f - ((v - 0.85f) / 0.15f).coerceIn(0f, 1f))
        if (from != null && to != null) {
            translationX = from.x + (to.x - size.width / 2 - from.x) * v
            translationY = from.y + (to.y - size.height / 2 - from.y) * v - 26.dp.toPx() * sin(PI.toFloat() * v)
            scaleX = 1f - 0.78f * v
            scaleY = scaleX
        }
    })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrayLineItem(row: TrayRow, pc: String, getting: Boolean, part: Float, modifier: Modifier, place: (Offset) -> Unit, off: () -> Unit) {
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
            TrayPicture(row, Modifier.onGloballyPositioned { place(it.positionInRoot()) }.size(46.dp).alpha(full))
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
            DropdownMenuItem({ Text("Take off the tray") }, { menu = false; off() })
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
