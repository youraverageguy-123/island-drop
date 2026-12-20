package app.islanddrop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.Stores

@Composable
fun HomeTab(a: MainActivity, openEntry: (String) -> Unit, typeText: () -> Unit, showAll: () -> Unit) {
    val context = LocalContext.current
    val link by IslandState.link.collectAsStateWithLifecycle()
    val historyVersion by IslandState.history.collectAsStateWithLifecycle()
    val pairingVersion by IslandState.pairing.collectAsStateWithLifecycle()
    val all = remember(historyVersion) { Stores.history(context).all() }
    val recent = remember(all) { all.take(10) }
    val waiting = remember(all) { all.count { it.sent && it.status == "waiting" } }
    var closedTips by remember { mutableStateOf(a.prefs.closedTips) }
    // Not on the first look, only once files have come and gone: the two permissions that keep them arriving.
    val tip = remember(pairingVersion, closedTips, recent.isEmpty()) {
        if (recent.isEmpty()) null else a.permissions().take(2).firstOrNull { !it.ok && it.title !in closedTips }
    }

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottomClearance()),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { PcCard(remember(pairingVersion) { a.prefs.pcName } ?: "Your PC", link, waiting) }
            if (tip != null) item {
                TipCard(tip) { closedTips = closedTips + tip.title; a.prefs.closedTips = closedTips }
            }

            item {
                SectionLabel("Send to PC")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionTile("Photos", Glyphs.Photos, Modifier.weight(1f), primary = true) { a.pickPhotos() }
                        ActionTile("Files", Glyphs.Folder, Modifier.weight(1f)) { a.pickFiles() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionTile("Paste", Glyphs.Paste, Modifier.weight(1f)) { a.pasteAndSend() }
                        ActionTile("Text", Glyphs.TextFields, Modifier.weight(1f)) { typeText() }
                    }
                }
            }

            item { TransfersSection() }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Recent", Modifier.weight(1f))
                    if (recent.isNotEmpty()) Text("See all", color = Island.Accent, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(Island.Pill).clickable(role = Role.Button) { showAll() }.padding(horizontal = 12.dp, vertical = 12.dp))
                }
                if (recent.isEmpty()) {
                    Text("Nothing yet. Files you send and receive show up here.", color = Island.Muted,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(recent, key = { it.id }) { e ->
                            Column(
                                Modifier.width(132.dp).clip(Island.Card).background(Island.Surface)
                                    .border(1.dp, Island.Stroke.copy(alpha = 0.6f), Island.Card)
                                    .clickable(role = Role.Button) { openEntry(e.id) }.padding(8.dp),
                            ) {
                                Box {
                                    EntryThumb(e, 116.dp, corner = 18.dp)
                                    if (!e.sent || e.isText) {
                                        Box(
                                            Modifier.align(Alignment.TopEnd).size(48.dp).clickable(role = Role.Button) { EntryActions.copy(context, e) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(Modifier.size(34.dp).clip(CircleShape).background(Island.Black.copy(alpha = 0.7f)),
                                                contentAlignment = Alignment.Center) {
                                                Icon(Glyphs.Copy, "Copy", tint = Island.Text, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(e.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(ago(e.at), style = MaterialTheme.typography.bodySmall, color = Island.Muted, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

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

@Composable
private fun ActionTile(title: String, icon: ImageVector, modifier: Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Column(
        modifier.clip(Island.Card).background(if (primary) Island.Accent else Island.Surface)
            .clickable(role = Role.Button, onClick = onClick).padding(18.dp),
    ) {
        Icon(icon, null, tint = if (primary) Island.OnAccent else Island.Accent, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (primary) Island.OnAccent else Island.Text)
    }
}
