package app.islanddrop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.Updater
import kotlinx.coroutines.launch
import java.util.Locale

/** A new version, once: what is in it, and both ways out. Nothing is downloaded before "Update". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(a: MainActivity) {
    val release by IslandState.update.collectAsStateWithLifecycle()
    val r = release
    if (!a.updateSheet.value || r == null) return
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val busy = a.updateDownloading.value
    fun away() { scope.launch { sheet.hide() }.invokeOnCompletion { a.updateLater() } }
    ModalBottomSheet(onDismissRequest = { a.updateLater() }, sheetState = sheet, containerColor = Island.Surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text("Island ${r.version} is here", style = MaterialTheme.typography.titleLarge)
            Text("You have ${Updater.installedVersion(a)}. The update is ${String.format(Locale.US, "%.1f", r.size / 1_000_000.0)} MB.",
                color = Island.Muted, style = MaterialTheme.typography.bodySmall)
            if (r.news.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                r.news.forEach { line ->
                    Row(Modifier.padding(vertical = 5.dp)) {
                        Box(Modifier.padding(top = 7.dp).size(6.dp).clip(CircleShape).background(Island.Accent))
                        Spacer(Modifier.width(12.dp))
                        Text(line, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            AnimatedVisibility(busy || a.updateFailed.value) {
                Column(Modifier.padding(top = 16.dp)) {
                    if (busy) LinearProgressIndicator(progress = { a.updateProgress.floatValue }, color = Island.Accent, trackColor = Island.Raised2,
                        modifier = Modifier.fillMaxWidth().clip(Island.Pill), drawStopIndicator = {}, gapSize = 0.dp)
                    else Text(a.updateStatus.value, color = Island.Orange, style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth()) {
                PillButton(if (busy) "Downloading\u2026" else if (a.updateFailed.value) "Try again" else "Update", { a.installUpdate(r) },
                    Modifier.weight(1f), enabled = !busy)
                Spacer(Modifier.width(10.dp))
                PillButton(if (busy) "Hide" else "Not now", ::away, Modifier.weight(1f), primary = false)
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** After "Not now": one line on Home, until it is closed there too. */
@Composable
fun UpdateLine(a: MainActivity, modifier: Modifier = Modifier) {
    val release by IslandState.update.collectAsStateWithLifecycle()
    val r = release ?: return
    val busy = a.updateDownloading.value
    Row(modifier.fillMaxWidth().clip(Island.Card).background(Island.Surface).clickable(role = Role.Button) { a.updateSheet.value = true }
        .padding(start = 18.dp, top = 6.dp, bottom = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (busy) "Getting Island ${r.version}, ${(a.updateProgress.floatValue * 100).toInt()} %" else "Island ${r.version}",
            style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (!busy) {
            PillButton("Update", { a.updateSheet.value = true; a.installUpdate(r) }, primary = false)
            IconAction(Icons.Filled.Close, "Don\u2019t show this version again", { a.updateLater(forGood = true) }, tint = Island.Muted)
        }
    }
}
