package app.islanddrop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.FileSaver
import app.islanddrop.Gallery
import app.islanddrop.IslandState
import app.islanddrop.PcShelf
import app.islanddrop.MainActivity
import app.islanddrop.Updater
import app.islanddrop.core.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsTab(a: MainActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by IslandState.pairing.collectAsStateWithLifecycle()
    val prefs = a.prefs
    val perms = remember(version) { a.permissions() }
    val folder = remember(version) { FileSaver(context).folderLabel() }
    val relay = a.relayHost.value
    // Local copies so the switches move at once (the prefs are written straight through).
    var autoAccept by remember { mutableStateOf(prefs.autoAccept) }
    var popup by remember { mutableStateOf(prefs.popupOnHome) }
    var clipSync by remember { mutableStateOf(prefs.clipboardSync) }
    var copyImages by remember { mutableStateOf(prefs.autoCopyImages) }
    var openLinks by remember { mutableStateOf(prefs.openLinks) }
    var shelf by remember { mutableStateOf(prefs.shelf) }
    var faceQuiet by remember { mutableStateOf(prefs.faceQuiet) }
    var autoUpdate by remember { mutableStateOf(prefs.autoUpdate) }
    var confirmUnpair by remember { mutableStateOf(false) }
    // Updates live in the activity, so switching tabs never stops a download.
    val available by app.islanddrop.IslandState.update.collectAsStateWithLifecycle()
    val updateState = a.updateStatus.value
    val downloading = a.updateDownloading.value
    val progress = a.updateProgress.floatValue
    val fingerprint = remember { a.signingFingerprint() }

    TabPage("Settings") {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomClearance()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                SectionLabel("Receiving")
                IslandCard {
                    Text("Save files to", style = MaterialTheme.typography.titleSmall)
                    Text(folder, color = Island.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Choose folder", { a.chooseFolder() }, primary = false, icon = Glyphs.Folder)
                        if (prefs.saveTree != null) PillButton("Use Downloads", { a.useDownloads() }, primary = false)
                    }
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = Island.Stroke)
                    SwitchRow("Receive automatically", "You can still Pause or Decline", autoAccept) { autoAccept = it; prefs.autoAccept = it }
                    SwitchRow("Island around the camera", "Over any app. Swipe it up or aside to send it away. Off: a notification", popup) { popup = it; prefs.popupOnHome = it }
                }
            }
            item {
                SectionLabel("Clipboard & links")
                IslandCard {
                    SwitchRow("Copy received images", "Photos from your PC are ready to paste the moment they arrive", copyImages) {
                        copyImages = it; prefs.autoCopyImages = it
                    }
                    SwitchRow("Copy from my PC automatically", "Text you copy on the PC lands here too (turn on clipboard sync in the PC mod)", clipSync) {
                        clipSync = it; prefs.clipboardSync = it
                    }
                    SwitchRow("Open links from my PC", if (openLinks && perms.getOrNull(2)?.ok == false)
                        "Needs “Display over other apps” below" else "Links you send from the PC open in the browser", openLinks) {
                        openLinks = it; prefs.openLinks = it
                    }
                }
            }
            item {
                SectionLabel("Photos")
                IslandCard {
                    val all = Gallery.access(context) == Gallery.Access.All
                    SwitchRow("Newest photos on my PC", if (all) "The last five on its Phone page, and new screenshots peek out. Only on this Wi-Fi"
                        else "Needs access to all photos, below", shelf && all) {
                        if (!all) a.askForPhotos() else { shelf = it; prefs.shelf = it; PcShelf.refresh?.invoke() }
                    }
                }
            }
            item {
                SectionLabel("Together with your PC")
                IslandCard {
                    val may = perms.lastOrNull()?.ok == true
                    SwitchRow("Quiet on its face", if (faceQuiet && !may) "Needs \u201CDo not disturb\u201D below"
                        else "Lay the phone down and it goes quiet with your PC. Alarms still ring", faceQuiet) { faceQuiet = it; prefs.faceQuiet = it }
                }
            }
            item {
                SectionLabel("Permissions")
                IslandCard {
                    perms.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(color = Island.Stroke, modifier = Modifier.padding(vertical = 4.dp))
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(p.title, style = MaterialTheme.typography.titleSmall)
                                Text(p.why, style = MaterialTheme.typography.bodySmall, color = Island.Muted)
                            }
                            Spacer(Modifier.width(10.dp))
                            if (p.ok) Icon(Icons.Filled.CheckCircle, "Allowed", tint = Island.Green)
                            else PillButton("Allow", p.fix)
                        }
                    }
                }
            }
            item {
                SectionLabel("Your PC")
                IslandCard {
                    Text(prefs.pcName ?: "Your PC", style = MaterialTheme.typography.titleSmall)
                    Text(if (relay.isEmpty()) "Connects on the same Wi-Fi" else "Connects on the same Wi-Fi, or through $relay",
                        color = Island.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    PillButton("Disconnect", { confirmUnpair = true }, primary = false, color = Island.Red)
                }
            }
            item {
                SectionLabel("About")
                IslandCard {
                    Text("Island ${Updater.installedVersion(context)}", style = MaterialTheme.typography.titleMedium)
                    if (fingerprint.isNotEmpty()) {
                        Text("Signed with Island's key · ${fingerprint.take(8)}…${fingerprint.takeLast(6)}",
                            color = Island.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (updateState.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(updateState, style = MaterialTheme.typography.bodySmall)
                    }
                    if (downloading) {
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { progress }, color = Island.Accent, trackColor = Island.Raised2,
                            modifier = Modifier.fillMaxWidth().clip(Island.Pill), drawStopIndicator = {}, gapSize = 0.dp)
                    }
                    Spacer(Modifier.height(12.dp))
                    val newer = available
                    if (newer != null) PillButton("Update to ${newer.version}", { a.installUpdate(newer) }, enabled = !downloading)
                    else PillButton("Check for updates", { a.checkForUpdate() }, primary = false)
                    Spacer(Modifier.height(4.dp))
                    SwitchRow("Tell me about new versions", "Looks on github.com a few times a day. Nothing is downloaded until you tap Update.", autoUpdate) { autoUpdate = it; prefs.autoUpdate = it }
                }
                Spacer(Modifier.height(10.dp))
                Text("End-to-end encrypted. Only this phone and your PC can read what you send.", color = Island.Faint,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
            }
        }
    }

    if (confirmUnpair) AlertDialog(
        onDismissRequest = { confirmUnpair = false }, containerColor = Island.Surface,
        title = { ObscuredTouchGuard(); Text("Disconnect from this PC?") },
        text = { Text("Files stop arriving until you scan a new code.", color = Island.Muted) },
        confirmButton = { TextButton({ confirmUnpair = false; a.unpair() }) { Text("Disconnect", color = Island.Red) } },
        dismissButton = { TextButton({ confirmUnpair = false }) { Text("Cancel", color = Island.Muted) } },
    )
}
