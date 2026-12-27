package app.islanddrop.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.Stores
import app.islanddrop.core.RemoveWords

@Composable
fun IslandApp(a: MainActivity) {
    val paired = a.paired.value
    // Disconnected on the PC while the app is open: read again whether there still is a pairing.
    val forgotten by IslandState.forgotten.collectAsStateWithLifecycle()
    LaunchedEffect(forgotten) { if (forgotten > 0) a.refreshPairing() }
    var onboarded by remember { mutableStateOf(a.prefs.onboarded) }

    Box(Modifier.fillMaxSize().background(Island.Black)) {
        when {
            paired == null -> Unit                                   // reading the pairing (a moment)
            !paired -> FirstRunScreen(a)
            a.justPaired.value || !onboarded -> ConnectedScreen(a) {
                a.prefs.onboarded = true
                onboarded = true
                a.justPaired.value = false
            }
            else -> { MainTabs(a); UpdateSheet(a) }
        }
        PairPromptDialog(a)
        PasteLinkDialog(a)
    }
}

@Composable
private fun PairPromptDialog(a: MainActivity) {
    val prompt = a.pairPrompt.value ?: return
    val relay = prompt.link.base.ifEmpty { null }?.let { android.net.Uri.parse(it).host ?: it }
    AlertDialog(
        onDismissRequest = { a.pairPrompt.value = null },
        containerColor = Island.Surface,
        title = {
            ObscuredTouchGuard()
            Text(if (prompt.replacing) "Connect to this PC instead?" else "Connect to this PC?")
        },
        text = {
            Text((if (prompt.replacing) "This phone is connected to another PC. " else "") +
                "Files you share will go to the PC that showed this code" +
                (if (relay != null) ", also through the relay at $relay." else ".") +
                (if (prompt.fromOtherApp) "\n\nThis code was handed to Island by another app. Only continue if you just opened it yourself." else ""),
                color = Island.Muted)
        },
        confirmButton = { TextButton(onClick = { a.doPair(prompt.link) }) { Text(if (prompt.replacing) "Switch" else "Connect", color = Island.Accent) } },
        dismissButton = { TextButton(onClick = { a.pairPrompt.value = null }) { Text(if (prompt.replacing) "Keep" else "Cancel", color = Island.Muted) } },
    )
}

// ── tabs ──────────────────────────────────────────────────────────────────────
enum class Tab(val label: String) { Home("Home"), History("History"), Settings("Settings") }

@Composable
fun MainTabs(a: MainActivity) {
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val snackbar = remember { SnackbarHostState() }
    // Outlives the tabs: an Undo or a message shown on History isn't cancelled by switching tabs.
    val scope = rememberCoroutineScope()
    var detail by rememberSaveable { mutableStateOf<String?>(null) }    // entry id shown in the detail sheet
    var typing by rememberSaveable { mutableStateOf(false) }
    val tabsState = rememberSaveableStateHolder()                       // each tab keeps its search, filter, scroll
    var tray by rememberSaveable { mutableStateOf(false) }
    val lives = remember { RowLives(scope) }
    val removed by Undos.history.now.collectAsStateWithLifecycle()
    BackHandler(enabled = tab != Tab.Home) { tab = Tab.Home }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(tab, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) }, label = "tab") { t ->
            tabsState.SaveableStateProvider(t.name) {
                when (t) {
                    Tab.Home -> HomeTab(a, openEntry = { detail = it }, typeText = { typing = true }, showAll = { tab = Tab.History }, openTray = { tray = true })
                    Tab.History -> HistoryTab(a, snackbar, scope, lives, openEntry = { detail = it })
                    Tab.Settings -> SettingsTab(a)
                }
            }
        }
        NavPill(tab, { tab = it }, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp))
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            SnackbarHost(snackbar)
            UndoPill(removed, { items -> RemoveWords.removed(items.size, items.count { !it.isText }) }, undo = {
                val items = Undos.history.back()
                lives.start(items.sortedByDescending { it.at }.map { it.id }, RowMove.Slide, leaving = false)
                Stores.history(a).restore(items)
            })
        }
    }
    if (tray) {
        BackHandler { tray = false }
        TrayScreen(a) { tray = false }
    }
    detail?.let { id -> DetailSheet(a, id) { detail = null } }
    if (typing) TypeTextSheet(a) { typing = false }
}

@Composable
private fun NavPill(tab: Tab, select: (Tab) -> Unit, modifier: Modifier) {
    Row(
        modifier.clip(Island.Pill).background(Island.Raised.copy(alpha = 0.96f)).border(1.dp, Island.Stroke, Island.Pill).padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Tab.entries.forEach { t ->
            val on = t == tab
            val icon: ImageVector = when (t) { Tab.Home -> Icons.Filled.Home; Tab.History -> Glyphs.History; Tab.Settings -> Icons.Filled.Settings }
            Row(
                Modifier.clip(Island.Pill).background(if (on) Island.Accent else Island.Raised.copy(alpha = 0f))
                    .selectable(selected = on, role = Role.Tab, onClick = { select(t) })
                    .heightIn(min = 48.dp).padding(horizontal = if (on) 18.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, t.label, tint = if (on) Island.OnAccent else Island.Muted, modifier = Modifier.size(22.dp))
                if (on) {
                    Spacer(Modifier.width(8.dp))
                    Text(t.label, color = Island.OnAccent, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Page frame for a tab: clear of the status bar and side cut-outs, with a large title. */
@Composable
fun TabPage(title: String, trailing: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.displaySmall, modifier = Modifier.weight(1f))
            trailing()
        }
        content()
    }
}
