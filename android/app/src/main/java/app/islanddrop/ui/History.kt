package app.islanddrop.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Clip
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.ReceivedHistory
import app.islanddrop.Stores
import app.islanddrop.core.HistoryFilter
import app.islanddrop.core.HistorySearch
import app.islanddrop.core.PutBack
import app.islanddrop.core.RemoveWords
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryTab(a: MainActivity, snackbar: SnackbarHostState, scope: CoroutineScope, lives: RowLives, openEntry: (String) -> Unit) {
    val context = LocalContext.current
    val version by IslandState.history.collectAsStateWithLifecycle()
    val all = remember(version) { Stores.history(context).all() }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var grid by remember { mutableStateOf(a.prefs.historyGrid) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    fun fits(e: ReceivedHistory.Entry) = filter.matches(e.dir, e.mime, e.isText) && HistorySearch.matches(query, e.name, e.text)
    val shown = remember(all, filter, query) { all.filter(::fits) }
    // Clearing takes what is shown, and never something still on its way.
    val narrowed = filter != HistoryFilter.All || query.isNotBlank()
    val clearable = shown.filter { !it.onItsWay }
    val removed by Undos.history.now.collectAsStateWithLifecycle()
    val going = removed?.items.orEmpty().filter { lives.leaving(it.id) && fits(it) }     // drawn until they are out
    val rows = if (going.isEmpty()) shown else PutBack.into(shown, going, { it.id }, { it.at })
    val listState = rememberLazyListState()
    var marked by remember { mutableStateOf(emptySet<String>()) }
    val selecting = selectMode || selected.isNotEmpty()
    BackHandler(enabled = selecting) { selected.clear(); selectMode = false }

    /** Off the list, with Undo. The files stay. */
    fun remove(ids: Set<String>, move: RowMove = RowMove.Slide) {
        val keys = shown.map { it.id }.filter { it in ids }
        val first = shown.getOrNull(listState.firstVisibleItemIndex)?.id?.let { f -> shown.takeWhile { it.id != f }.count { it.id in ids } } ?: 0
        val gone = Stores.history(context).take(ids)
        if (gone.isEmpty()) return
        lives.start(keys, move, leaving = true) { it - first }
        Undos.history.took(gone, Undos.time(context))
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
            IconAction(Icons.Filled.Delete, "Delete", {
                // Only files saved here leave a choice to make.
                if (all.any { it.id in selected && it.uri != null && !it.sent }) confirmDelete = true
                else { remove(selected.toSet()); selected.clear(); selectMode = false }
            }, tint = Island.Red)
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
                    DropdownMenuItem(text = { Text(if (narrowed) "Clear what's shown" else "Clear the list") },
                        onClick = { menu = false; remove(clearable.map { it.id }.toSet()) }, enabled = clearable.isNotEmpty())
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

        if (rows.isEmpty()) {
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
                    Box(Modifier.animateItem().aspectRatio(1f).clip(RoundedCornerShape(18.dp))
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
            LazyColumn(state = listState, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = bottomClearance())) {
                items(rows, key = { it.id }) { e ->
                    val life = lives.now[e.id]
                    val current by rememberUpdatedState(e)
                    val state = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                        when (v) {
                            SwipeToDismissBoxValue.StartToEnd -> { EntryActions.copy(context, current); false }   // copy, stay
                            SwipeToDismissBoxValue.EndToStart -> { remove(setOf(current.id), RowMove.Shut); true }
                            else -> false
                        }
                    }, positionalThreshold = { it * 0.35f })
                    // An entry brought back by Undo keeps its saved swipe state: put the row back in place.
                    LaunchedEffect(e.id, life == null || life.leaving) {
                        if (life?.leaving != true && state.currentValue != SwipeToDismissBoxValue.Settled) state.snapTo(SwipeToDismissBoxValue.Settled)
                    }
                    SwipeToDismissBox(
                        state = state,
                        enableDismissFromStartToEnd = !e.sent || e.isText,
                        enableDismissFromEndToStart = !selecting,
                        backgroundContent = { SwipeBackground(state.dismissDirection) },
                        // The rows see to it themselves while some come or go.
                        modifier = Modifier.listMoves(this, lives).rowLife(life, Island.Tile),
                    ) {
                        HistoryRow(e, e.id in selected || (life?.leaving == true && e.id in marked), onClick = { onClick(e) }, onLong = { onLong(e) },
                            onCopy = { EntryActions.copy(context, e) })
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        val items = all.filter { it.id in selected }
        fun done() { confirmDelete = false; selected.clear(); selectMode = false }
        RemoveChoice(items.size, items.count { it.uri != null && !it.sent }, close = { confirmDelete = false },
            onlyList = {
                val ids = items.map { it.id }.toSet()
                marked = ids
                done()
                remove(ids)
            },
            filesToo = {
                done()
                scope.launch {
                    var kept = 0
                    for (e in items.filter { it.uri != null && !it.sent }) if (!EntryActions.deleteFile(context, e)) kept++
                    Stores.history(context).removeAll(items.filter { it.uri == null || it.sent }.map { it.id }.toSet())
                    if (kept > 0) snackbar.showSnackbar("$kept file${if (kept == 1) "" else "s"} couldn't be deleted · delete in My Files")
                }
            })
    }
}

/** The bin on picked entries: only off the list (with Undo), or the saved files too (for good). */
@Composable
private fun RemoveChoice(count: Int, files: Int, close: () -> Unit, onlyList: () -> Unit, filesToo: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        ObscuredTouchGuard()
        val open = remember { MutableTransitionState(false).apply { targetState = true } }
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Cancel", onClick = close), contentAlignment = Alignment.BottomCenter) {
            AnimatedVisibility(open, enter = fadeIn(tween(280)) + slideInVertically(tween(280)) { it / 5 }) {
                Column(Modifier.navigationBarsPadding().padding(12.dp).widthIn(max = 480.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Island.Surface)
                    .border(1.dp, Island.Stroke, RoundedCornerShape(28.dp)).clickable(remember { MutableInteractionSource() }, null) {}.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Remove $count item${if (count == 1) "" else "s"}?", style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp))
                    Text(RemoveWords.saved(count, files), color = Island.Muted, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 16.dp))
                    Choice(Island.Accent, onlyList) { Text("Only from the list", color = Island.OnAccent, style = MaterialTheme.typography.labelLarge) }
                    Spacer(Modifier.height(10.dp))
                    Choice(Island.Raised, filesToo) {
                        Text(if (files == 1) "Delete the file too" else "Delete the files too", color = Island.Red, style = MaterialTheme.typography.labelLarge)
                        Text("This can't be undone", color = Island.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(6.dp))
                    Choice(Island.Surface, close) { Text("Cancel", color = Island.Muted, style = MaterialTheme.typography.labelLarge) }
                }
            }
        }
    }
}

@Composable
private fun Choice(color: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Island.Pill).background(color).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { content() }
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
    if (direction == SwipeToDismissBoxValue.Settled) return
    if (direction == SwipeToDismissBoxValue.StartToEnd) SwipeSays("Copy", Glyphs.Copy, Island.Accent, Island.OnAccent, Arrangement.Start, Island.Tile)
    else SwipeSays("Remove", Icons.Filled.Delete, Island.Red, Island.Text, Arrangement.End, Island.Tile)
}

/** What a swiped row uncovers. */
@Composable
fun SwipeSays(text: String, icon: ImageVector, back: Color, color: Color, side: Arrangement.Horizontal, shape: Shape, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxSize().clip(shape).background(back).padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = side) {
        Icon(icon, null, tint = color)
        Spacer(Modifier.width(10.dp))
        Text(text, color = color, style = MaterialTheme.typography.labelLarge)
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
