package app.islanddrop.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandService
import app.islanddrop.IslandState
import app.islanddrop.core.Pretty
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One thing being shared: a file (with its URI, for a thumbnail while the share's grant lasts) or a text. */
data class Outgoing(val uri: Uri?, val name: String, val mime: String, val size: Long, val text: String? = null)

/**
 * Share → Island: shows what is going to the PC while it goes. batch == null: the files are still being opened.
 * Closing the sheet only hides it (the notification keeps the progress and Cancel).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendSheet(batch: String?, items: List<Outgoing>, refused: Int, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val transfers by IslandState.transfers.collectAsStateWithLifecycle()
    val batches by IslandState.batches.collectAsStateWithLifecycle()
    val live = transfers.values.filter { batch != null && it.batch == batch }.associateBy { it.index }
    val ended = (if (batch == null) null else batches[batch]) ?: emptyMap()
    // "Waiting for the PC" isn't an end: once it goes after all, the live state counts.
    fun stateOf(i: Int): IslandState.Transfer? = ended[i]?.takeIf { it.phase != IslandState.Phase.Waiting || live[i] == null } ?: live[i]
    val dismiss: () -> Unit = { scope.launch { sheet.hide() }.invokeOnCompletion { close() } }

    val total = items.sumOf { maxOf(0L, it.size) }.coerceAtLeast(1)
    val running = live.values.firstOrNull { !it.finished }
    val doneBytes = items.indices.sumOf { i ->
        val t = stateOf(i)
        when {
            t == null -> 0L
            t.phase == IslandState.Phase.Done -> maxOf(0L, items[i].size)
            else -> t.done
        }
    }
    val allDone = batch != null && items.isNotEmpty() && items.indices.all { stateOf(it)?.let { t -> t.finished || t.phase == IslandState.Phase.Waiting && ended[it] === t } == true }
    val later = items.indices.count { stateOf(it)?.phase == IslandState.Phase.Waiting }
    val failed = ended.values.count { it.phase == IslandState.Phase.Failed || it.phase == IslandState.Phase.Cancelled }
    LaunchedEffect(allDone, failed) {
        if (allDone && failed == 0) { delay(if (later > 0) 2600 else 1300); dismiss() }
    }
    val count = "${items.size} item${if (items.size == 1) "" else "s"}"

    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Island.Surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text(
                when {
                    batch == null -> "Getting it ready…"
                    allDone && failed == 0 && later > 0 -> "Saved for your PC"
                    allDone && failed == 0 -> "Sent to your PC ✓"
                    allDone -> "Finished with problems"
                    else -> "Sending to your PC"
                },
                style = MaterialTheme.typography.titleLarge,
            )
            val line = when {
                batch == null -> "Opening what you shared"
                allDone && failed == 0 && later > 0 -> "It isn't on this Wi-Fi. This sends by itself when it's back."
                allDone -> if (failed > 0) "$failed of ${items.size} didn't go" else count
                running != null && running.phase == IslandState.Phase.Waiting -> "Waiting for the PC to catch up"
                running != null -> listOf("$count · ${Pretty.bytes(total)}", Pretty.progressLine(running.bytesPerSec, running.secondsLeft))
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                else -> "$count · ${Pretty.bytes(total)}"
            }
            Text(line + if (refused > 0) " · $refused couldn't be opened" else "", color = Island.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(12.dp))
            if (batch == null) {
                LinearProgressIndicator(color = Island.Accent, trackColor = Island.Raised2, gapSize = 0.dp,
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(Island.Pill))
            } else {
                LinearProgressIndicator(
                    progress = { if (allDone) 1f else (doneBytes.toFloat() / total).coerceIn(0f, 1f) },
                    color = if (allDone && failed == 0 && later == 0) Island.Green else Island.Accent, trackColor = Island.Raised2,
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(Island.Pill), drawStopIndicator = {}, gapSize = 0.dp,
                )
            }
            Spacer(Modifier.height(14.dp))
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(items) { i, item -> OutgoingRow(item, stateOf(i)) }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (batch != null && !allDone) {
                    PillButton("Cancel", {
                        live.values.filter { !it.finished }.forEach { IslandService.control(context, IslandService.ACTION_CANCEL_SEND, it.key) }
                        dismiss()
                    }, Modifier.weight(1f), primary = false, color = Island.Red)
                }
                PillButton(if (allDone) "Done" else "Hide", dismiss, Modifier.weight(1f), primary = allDone)
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun OutgoingRow(item: Outgoing, t: IslandState.Transfer?) {
    val thumb = if (item.uri != null && (item.mime.startsWith("image/") || item.mime.startsWith("video/"))) rememberThumb(item.uri, 48.dp) else null
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Island.Raised), contentAlignment = Alignment.Center) {
            when {
                thumb != null -> androidx.compose.foundation.Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp))
                item.text != null -> Icon(Glyphs.TextFields, null, tint = Island.Muted)
                else -> Text(item.name.substringAfterLast('.', "").uppercase().take(4).ifEmpty { "FILE" },
                    style = MaterialTheme.typography.labelSmall, color = Island.Muted)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.text?.replace(Regex("\\s+"), " ")?.take(120) ?: item.name, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (t == null) (if (item.size >= 0) "${Pretty.bytes(item.size)} · waiting" else "Waiting") else transferLine(t),
                style = MaterialTheme.typography.bodySmall,
                color = when (t?.phase) {
                    IslandState.Phase.Done -> Island.Green
                    IslandState.Phase.Failed, IslandState.Phase.Cancelled -> Island.Red
                    else -> Island.Muted
                },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
