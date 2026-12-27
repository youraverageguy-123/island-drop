package app.islanddrop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Gallery
import app.islanddrop.IslandState
import app.islanddrop.Clicker
import app.islanddrop.MainActivity
import app.islanddrop.Stores

@Composable
fun HomeTab(a: MainActivity, openEntry: (String) -> Unit, typeText: () -> Unit, showAll: () -> Unit, openTray: () -> Unit) {
    val context = LocalContext.current
    val link by IslandState.link.collectAsStateWithLifecycle()
    val historyVersion by IslandState.history.collectAsStateWithLifecycle()
    val pairingVersion by IslandState.pairing.collectAsStateWithLifecycle()
    val all = remember(historyVersion) { Stores.history(context).all() }
    val recent = remember(all) { all.take(5) }
    val show by Clicker.show.collectAsStateWithLifecycle()
    val tickets by app.islanddrop.Tickets.all.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.islanddrop.Tickets.load(context) }
    val waiting = remember(all) { all.count { it.sent && it.status == "waiting" } }
    val pc = remember(pairingVersion) { a.prefs.pcName } ?: "Your PC"
    var closedTips by remember { mutableStateOf(a.prefs.closedTips) }
    fun close(title: String) { closedTips = closedTips + title; a.prefs.closedTips = closedTips }
    // Not on the first look, only once files have come and gone: the two permissions that keep them arriving.
    val tip = remember(pairingVersion, closedTips, recent.isEmpty()) {
        if (recent.isEmpty()) null else a.permissions().take(2).firstOrNull { !it.ok && it.title !in closedTips }
    }
    val access = remember(pairingVersion) { Gallery.access(context) }
    val photos = rememberNewestPhotos(30, access)
    val flick = remember { FlickState() }
    val flicking = access != Gallery.Access.None && !photos.isNullOrEmpty()
    val side = Modifier.padding(horizontal = 16.dp)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            contentPadding = PaddingValues(top = 12.dp, bottom = bottomClearance()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            // With photos to flick, the island at the top says which PC and whether it is there.
            if (flicking) item(key = "newest") { NewestPhotos(a, photos!!, flick, link) }
            else item(key = "pc") { Box(side) { PcCard(pc, link, waiting) } }
            if (a.updateLine.value) item(key = "update") { UpdateLine(a, side) }
            if (show != null) item(key = "clicker") { Box(side) { ClickerCard { Clicker.open(context) } } }
            if (!tickets.isNullOrEmpty()) item(key = "ticket") { Box(side) { TicketCard(tickets!!) { t -> context.startActivity(app.islanddrop.TicketActivity.open(context, t.key)) } } }
            if (tip != null) item(key = "tip") { Box(side) { TipCard(tip) { close(tip.title) } } }
            if (access == Gallery.Access.None && PHOTOS_TIP !in closedTips) item(key = "allow") {
                Box(side) { AllowPhotosCard({ a.askForPhotos() }) { close(PHOTOS_TIP) } }
            }
            item(key = "send") { SendRow(a, typeText) }
            item(key = "tray") { TrayLine(openTray) }
            item(key = "transfers") { Box(side) { TransfersSection() } }
            item(key = "recent") {
                Column {
                    Row(Modifier.padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionLabel("Recent", Modifier.weight(1f))
                        if (recent.isNotEmpty()) Text("See all", color = Island.Accent, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.clip(Island.Pill).clickable(role = Role.Button) { showAll() }.padding(horizontal = 12.dp, vertical = 12.dp))
                    }
                    if (recent.isEmpty()) {
                        Text("Nothing yet. Files you send and receive show up here.", color = Island.Muted,
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp))
                    }
                    recent.forEach { e -> androidx.compose.runtime.key(e.id) { RecentRow(e, pc) { openEntry(e.id) } } }
                }
            }
        }
        if (flicking) FlickOverlay(flick, link)
    }
}

private const val PHOTOS_TIP = "Photos"

/** Live transfers: collected here so a progress tick redraws only this card, not the whole Home tab. */
@Composable
private fun TransfersSection() {
    val transfers by IslandState.transfers.collectAsStateWithLifecycle()
    val active = transfers.values.sortedBy { it.key }
    if (active.isEmpty()) return
    Column {
        SectionLabel(if (active.any { !it.finished }) "In progress" else "Just now")
        IslandCard(padding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
            active.forEach { androidx.compose.runtime.key(it.key) { TransferRow(it) } }
        }
    }
}

/** Which PC this is, and whether it can be reached right now. */
@Composable
private fun PcCard(name: String, link: IslandState.Link, waiting: Int) {
    Row(Modifier.fillMaxWidth().clip(Island.Card).background(Island.Surface).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp).clip(Island.Tile).background(Island.Raised), contentAlignment = Alignment.Center) {
            Icon(Glyphs.Pc, null, tint = Island.Text, modifier = Modifier.size(25.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (link == IslandState.Link.None) Island.Orange else Island.Green))
                Spacer(Modifier.width(8.dp))
                val where = when (link) {
                    IslandState.Link.Wifi -> "On this Wi-Fi"
                    IslandState.Link.Relay -> "Over the internet"
                    IslandState.Link.None -> "Not on this Wi-Fi"
                }
                Text(if (waiting > 0 && link == IslandState.Link.None) "$where · $waiting waiting to send" else where,
                    color = Island.Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** While a slideshow runs on the PC: this phone can turn its pages, also after "Not now". */
@Composable
private fun ClickerCard(open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Island.Card).background(Island.Surface).padding(start = 18.dp, top = 16.dp, bottom = 14.dp, end = 18.dp)) {
        Text("You\u2019re presenting on your PC", style = MaterialTheme.typography.titleSmall)
        Text("This phone can turn the pages and point at things.", style = MaterialTheme.typography.bodySmall, color = Island.Muted)
        Spacer(Modifier.height(10.dp))
        PillButton("Use as clicker", open)
    }
}

/** A permission that is missing, with the way to give it and the way to be left alone. */
@Composable
private fun TipCard(p: MainActivity.Perm, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(Island.Card).background(Island.Surface).padding(start = 18.dp, top = 8.dp, bottom = 14.dp, end = 6.dp)) {
        Column(Modifier.weight(1f).padding(top = 8.dp)) {
            Text(p.title, style = MaterialTheme.typography.titleSmall)
            Text(p.why, style = MaterialTheme.typography.bodySmall, color = Island.Muted)
            Spacer(Modifier.height(10.dp))
            PillButton("Allow", p.fix, primary = false)
        }
        IconAction(Icons.Filled.Close, "Close", close, tint = Island.Muted)
    }
}
