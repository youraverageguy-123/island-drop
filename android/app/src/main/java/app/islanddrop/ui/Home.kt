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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
    val status by IslandState.status.collectAsStateWithLifecycle()
    val historyVersion by IslandState.history.collectAsStateWithLifecycle()
    val pairingVersion by IslandState.pairing.collectAsStateWithLifecycle()
    val recent = remember(historyVersion) { Stores.history(context).all().take(10) }
    val missing = remember(pairingVersion) { a.permissions().filter { !it.ok } }

    TabPage("Island", trailing = { StatusPill(status) }) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomClearance()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (missing.isNotEmpty()) item {
                val p = missing.first()
                Row(
                    Modifier.fillMaxWidth().clip(Island.Card).background(Island.Orange.copy(alpha = 0.12f))
                        .border(1.dp, Island.Orange.copy(alpha = 0.35f), Island.Card).clickable(role = Role.Button, onClick = p.fix)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Warning, null, tint = Island.Orange)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Needs: ${p.title}", style = MaterialTheme.typography.titleSmall)
                        Text(p.why, style = MaterialTheme.typography.bodySmall, color = Island.Muted)
                    }
                    Text("Allow", color = Island.Orange, style = MaterialTheme.typography.labelLarge)
                }
            }

            item {
                SectionLabel("Send to PC")
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionTile("Photos", "Gallery", Glyphs.Photos, Modifier.weight(1f), primary = true) { a.pickPhotos() }
                        ActionTile("Files", "Any file", Glyphs.Folder, Modifier.weight(1f)) { a.pickFiles() }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ActionTile("Paste & send", "Your clipboard", Glyphs.Paste, Modifier.weight(1f)) { a.pasteAndSend() }
                        ActionTile("Type text", "A note or link", Glyphs.TextFields, Modifier.weight(1f)) { typeText() }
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
                    IslandCard {
                        Text("Nothing yet", style = MaterialTheme.typography.titleSmall)
                        Text("Share anything to Island, or drop a file on the PC's island to send it here.",
                            color = Island.Muted, style = MaterialTheme.typography.bodySmall)
                    }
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

@Composable
private fun ActionTile(title: String, sub: String, icon: ImageVector, modifier: Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Column(
        modifier.clip(Island.Card).background(if (primary) Island.Accent else Island.Surface)
            .border(1.dp, if (primary) Island.Accent else Island.Stroke.copy(alpha = 0.6f), Island.Card)
            .clickable(role = Role.Button, onClick = onClick).padding(16.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(if (primary) Island.OnAccent.copy(alpha = 0.12f) else Island.Raised),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (primary) Island.OnAccent else Island.Accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = if (primary) Island.OnAccent else Island.Text)
        Text(sub, style = MaterialTheme.typography.bodySmall, color = if (primary) Island.OnAccent.copy(alpha = 0.7f) else Island.Muted)
    }
}
