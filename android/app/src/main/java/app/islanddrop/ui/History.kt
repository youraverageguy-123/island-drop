package app.islanddrop.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Clip
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.ReceivedHistory
import app.islanddrop.Stores
import app.islanddrop.core.HistoryFilter
import app.islanddrop.core.HistorySearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryTab(a: MainActivity, snackbar: SnackbarHostState, scope: CoroutineScope, openEntry: (String) -> Unit) {
    val context = LocalContext.current
    val version by IslandState.history.collectAsStateWithLifecycle()
    val all = remember(version) { Stores.history(context).all() }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var grid by remember { mutableStateOf(a.prefs.historyGrid) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    val shown = remember(all, filter, query) {
        all.filter { filter.matches(it.dir, it.mime, it.isText) && HistorySearch.matches(query, it.name, it.text) }
    }
    val selecting = selectMode || selected.isNotEmpty()
    BackHandler(enabled = selecting) { selected.clear(); selectMode = false }

    fun removeWithUndo(e: ReceivedHistory.Entry) {
        EntryActions.remove(context, e)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar("Removed from the list", actionLabel = "Undo", duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) EntryActions.restore(context, e)
        }
    }

    val onClick: (ReceivedHistory.Entry) -> Unit = { e ->
        if (selecting) { if (e.id in selected) selected.remove(e.id) else selected.add(e.id) } else openEntry(e.id)
    }
    val onLong: (ReceivedHistory.Entry) -> Unit = { e -> if (e.id !in selected) selected.add(e.id) }

    TabPage(if (selecting) "${selected.size} selected" else "History", trailing = {
        if (selecting) {
            IconAction(Icons.Filled.Share, "Share", {
                shareMany(context, all.filter { it.id in selected && (it.text != null || (!it.sent && it.uri != null)) })
            })
            IconAction(Icons.Filled.Delete, "Delete", { if (selected.isNotEmpty()) confirmDelete = true }, tint = Island.Red)
            IconAction(Icons.Filled.Close, "Done", { selected.clear(); selectMode = false })
        } else {
            IconAction(if (grid) Icons.AutoMirrored.Filled.List else Glyphs.Grid, if (grid) "Show as a list" else "Show as a grid", {
                grid = !grid
                a.prefs.historyGrid = grid
            })
            Box {
                IconAction(Icons.Filled.MoreVert, "More", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Island.Raised) {
                    DropdownMenuItem(text = { Text("Select") }, onClick = { menu = false; selectMode = true }, enabled = all.isNotEmpty())
                    DropdownMenuItem(text = { Text("Clear the list") }, onClick = { menu = false; confirmClear = true },
                        enabled = all.isNotEmpty())
                }
            }
        }
    }) {
        // Search and filters.
        TextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search names and text", color = Island.Faint) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Island.Muted) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear the search", tint = Island.Muted) } },
            shape = Island.Pill,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Island.Raised, unfocusedContainerColor = Island.Raised,
                focusedIndicatorColor = Island.Raised, unfocusedIndicatorColor = Island.Raised, cursorColor = Island.Accent,
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(HistoryFilter.entries) { f ->
                FilterChip(
                    selected = f == filter, onClick = { filter = f }, label = { Text(f.label) }, shape = Island.Pill,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Island.Raised, labelColor = Island.Muted,
                        selectedContainerColor = Island.Accent, selectedLabelColor = Island.OnAccent,
                    ),
                    border = null,
                )
            }
        }
        if (all.isNotEmpty() && !selecting) {
            Text("Tip: swipe right to copy, left to remove, press and hold to select.", color = Island.Faint,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 22.dp, vertical = 6.dp))
        }

        if (shown.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Icon(Glyphs.History, null, tint = Island.Raised2, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text(if (all.isEmpty()) "Nothing sent or received yet" else "Nothing matches", style = MaterialTheme.typography.titleSmall)
                Text(if (all.isEmpty()) "What you send and receive shows up here." else "Try another filter or search.",
                    color = Island.Muted, style = MaterialTheme.typography.bodySmall)
            }
        } else if (grid) {
            LazyVerticalGrid(GridCells.Adaptive(108.dp), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomClearance()),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.id }) { e ->
                    val on = e.id in selected
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp))
                        .semantics(mergeDescendants = true) { contentDescription = e.title + ", " + subline(e) }
                        .combinedClickable(onClick = { onClick(e) }, onLongClick = { onLong(e) })) {
                        if (e.isVisual) {
                            EntryThumb(e, 140.dp, Modifier.fillMaxSize(), corner = 18.dp)
                        } else {
                            Column(Modifier.fillMaxSize().background(Island.Surface).padding(10.dp)) {
                                EntryThumb(e, 34.dp, corner = 10.dp)
                                Spacer(Modifier.weight(1f))
                                Text(e.title, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (on) SelectedMark(Modifier.align(Alignment.TopStart).padding(6.dp))
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottomClearance())) {
                items(shown, key = { it.id }) { e ->
                    val current by rememberUpdatedState(e)
                    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                        when (v) {
                            SwipeToDismissBoxValue.StartToEnd -> { EntryActions.copy(context, current); false }   // copy, stay
                            SwipeToDismissBoxValue.EndToStart -> { removeWithUndo(current); true }
                            else -> false
                        }
                    }, positionalThreshold = { it * 0.35f })
                    // An entry brought back by Undo keeps its saved swipe state: put the row back in place.
                    LaunchedEffect(e.id) { if (state.currentValue != SwipeToDismissBoxValue.Settled) state.reset() }
                    SwipeToDismissBox(
                        state = state,
                        enableDismissFromStartToEnd = !e.sent || e.isText,
                        enableDismissFromEndToStart = !selecting,
                        backgroundContent = { SwipeBackground(state.dismissDirection) },
                        modifier = Modifier.animateItem(),
                    ) {
                        HistoryRow(e, e.id in selected, onClick = { onClick(e) }, onLong = { onLong(e) },
                            onCopy = { EntryActions.copy(context, e) })
                    }
                }
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, containerColor = Island.Surface,
        title = { ObscuredTouchGuard(); Text("Clear the list?") },
        text = { Text("The files stay where they were saved.", color = Island.Muted) },
        confirmButton = { TextButton({ Stores.history(context).clear(); confirmClear = false }) { Text("Clear", color = Island.Red) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel", color = Island.Muted) } },
    )
    if (confirmDelete) {
        val items = all.filter { it.id in selected }
        val files = items.count { it.uri != null && !it.sent }
        AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = Island.Surface,
            title = {
                ObscuredTouchGuard()
                Text(if (files > 0) "Delete ${items.size} item${if (items.size == 1) "" else "s"}?" else "Remove from the list?")
            },
            text = {
                Text(if (files > 0) "$files saved file${if (files == 1) " is" else "s are"} deleted from the phone. This can't be undone."
                     else "Only the list entries go; nothing else is touched.", color = Island.Muted)
            },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    val chosen = items.toList()
                    selected.clear()
                    selectMode = false
                    scope.launch {
                        var kept = 0
                        for (e in chosen.filter { it.uri != null && !it.sent }) if (!EntryActions.deleteFile(context, e)) kept++
                        Stores.history(context).removeAll(chosen.filter { it.uri == null || it.sent }.map { it.id }.toSet())
                        if (kept > 0) snackbar.showSnackbar("$kept file${if (kept == 1) "" else "s"} couldn't be deleted · delete in My Files")
                    }
                }) { Text("Delete", color = Island.Red) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel", color = Island.Muted) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(e: ReceivedHistory.Entry, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit, onCopy: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Island.Tile).background(if (selected) Island.Raised else Island.Black)
            .combinedClickable(onClick = onClick, onLongClick = onLong).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            EntryThumb(e, 52.dp)
            if (selected) SelectedMark(Modifier.align(Alignment.TopStart))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(subline(e), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (e.sent && e.status == "delivered") Island.Green else Island.Muted)
        }
        if (!e.sent || e.isText) {
            IconButton(onClick = onCopy) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Island.Raised), contentAlignment = Alignment.Center) {
                    Icon(Glyphs.Copy, "Copy", tint = Island.Text, modifier = Modifier.size(18.dp))
                }
            }
        } else if (canTakeBack(e)) TakeBackButton(e)
    }
}

@Composable
private fun SelectedMark(modifier: Modifier) {
    Box(modifier.size(22.dp).clip(CircleShape).background(Island.Accent), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.CheckCircle, "Selected", tint = Island.OnAccent, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SwipeBackground(direction: SwipeToDismissBoxValue) {
    val copy = direction == SwipeToDismissBoxValue.StartToEnd
    if (direction == SwipeToDismissBoxValue.Settled) return
    Row(
        Modifier.fillMaxSize().clip(Island.Tile).background(if (copy) Island.Accent else Island.Red).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (copy) Arrangement.Start else Arrangement.End,
    ) {
        Icon(if (copy) Glyphs.Copy else Icons.Filled.Delete, null, tint = if (copy) Island.OnAccent else Island.Text)
        Spacer(Modifier.width(10.dp))
        Text(if (copy) "Copy" else "Remove", color = if (copy) Island.OnAccent else Island.Text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Shares several items at once: files through Island's read-only copy URIs, texts as the message text. */
private fun shareMany(context: android.content.Context, items: List<ReceivedHistory.Entry>) {
    if (items.isEmpty()) return
    if (items.size == 1) { EntryActions.share(context, items[0]); return }
    val files = items.filter { it.text == null }
    val texts = items.mapNotNull { it.text }
    val intent = if (files.isEmpty()) {
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n\n"))
    } else {
        val uris = ArrayList(files.map { Clip.uriFor(it) })
        Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType("*/*").apply {
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            if (texts.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n\n"))   // apps that take both keep the texts
            clipData = android.content.ClipData.newRawUri(files[0].name, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
        }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(android.content.ComponentName(context, app.islanddrop.SendActivity::class.java))))
    }
}
