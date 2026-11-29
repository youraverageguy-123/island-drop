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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity

@Composable
fun IslandApp(a: MainActivity) {
    val pairingVersion by IslandState.pairing.collectAsStateWithLifecycle()
    val paired = a.paired.value
    var onboarded by remember { mutableStateOf(a.prefs.onboarded) }
    val missing = remember(pairingVersion) { a.permissions().count { !it.ok } }

    Box(Modifier.fillMaxSize().background(Island.Black)) {
        when {
            paired == null -> Unit                                   // reading the pairing (a moment)
            !paired -> PairingScreen(a)
            !onboarded && missing > 0 -> PermissionsFlow(a) { a.prefs.onboarded = true; onboarded = true }
            else -> {
                // Shown once: a permission revoked later is flagged on Home, not by this flow again.
                LaunchedEffect(Unit) { if (!a.prefs.onboarded) { a.prefs.onboarded = true; onboarded = true } }
                MainTabs(a)
            }
        }
        PairPromptDialog(a)
    }
}

@Composable
private fun PairPromptDialog(a: MainActivity) {
    val prompt = a.pairPrompt.value ?: return
    val host = android.net.Uri.parse(prompt.link.base).host ?: prompt.link.base
    AlertDialog(
        onDismissRequest = { a.pairPrompt.value = null },
        containerColor = Island.Surface,
        title = {
            ObscuredTouchGuard()
            Text(if (prompt.replacing) "Replace the current pairing?" else "Pair with this PC?")
        },
        text = {
            Text((if (prompt.replacing) "This phone is paired with another PC. " else "") +
                "Files you share will go to the PC that showed this code, through the relay at $host." +
                (if (prompt.fromOtherApp) "\n\nThis code was handed to Island by another app. Only continue if you just opened it yourself." else ""),
                color = Island.Muted)
        },
        confirmButton = { TextButton(onClick = { a.doPair(prompt.link) }) { Text(if (prompt.replacing) "Replace" else "Pair", color = Island.Accent) } },
        dismissButton = { TextButton(onClick = { a.pairPrompt.value = null }) { Text(if (prompt.replacing) "Keep" else "Cancel", color = Island.Muted) } },
    )
}

// ── first run ─────────────────────────────────────────────────────────────────
@Composable
fun PairingScreen(a: MainActivity) {
    var link by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(48.dp))
        Box(Modifier.clip(Island.Pill).background(Island.Black).border(1.dp, Island.Stroke, Island.Pill)
            .padding(horizontal = 28.dp, vertical = 12.dp)) {
            Text("Island", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(28.dp))
        Text("Files, photos and text between this phone and your PC", style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text("End-to-end encrypted, through your own relay.", color = Island.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(40.dp))
        IslandCard {
            Text("1. On the PC", style = MaterialTheme.typography.titleSmall, color = Island.Accent)
            Text("Right-click the island › Island Drop › Pair phone.", color = Island.Muted)
            Spacer(Modifier.height(14.dp))
            Text("2. Scan the code", style = MaterialTheme.typography.titleSmall, color = Island.Accent)
            Spacer(Modifier.height(12.dp))
            PillButton("Scan pairing QR", { a.scan() }, Modifier.fillMaxWidth(), icon = Glyphs.QrScan, enabled = !a.pairing.value)
        }
        Spacer(Modifier.height(16.dp))
        IslandCard {
            Text("Or paste the pairing link", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = link, onValueChange = { link = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("https://…/p#…", color = Island.Faint) }, shape = Island.Tile,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Island.Accent, unfocusedBorderColor = Island.Stroke),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (link.isNotBlank()) a.pairWith(link) }),
            )
            Spacer(Modifier.height(12.dp))
            PillButton("Pair", { a.pairWith(link) }, Modifier.fillMaxWidth(), primary = false, enabled = link.isNotBlank() && !a.pairing.value)
        }
        if (a.pairing.value) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Island.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text("Pairing…", color = Island.Muted)
            }
        }
    }
}

/** One step per missing permission, each saying why; Skip moves on (the Home banner remembers). */
@Composable
fun PermissionsFlow(a: MainActivity, done: () -> Unit) {
    val version by IslandState.pairing.collectAsStateWithLifecycle()
    val perms = remember(version) { a.permissions() }
    val skipped = remember { mutableStateListOf<String>() }
    val step = perms.firstOrNull { !it.ok && it.title !in skipped }
    if (step == null) {
        LaunchedEffect(Unit) { done() }
        return
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(40.dp))
        Text("Paired ✓", color = Island.Green, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text("A few permissions", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text("So files from your PC arrive while Island is closed.", color = Island.Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(28.dp))
        perms.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(if (p.ok) Island.Green else if (p == step) Island.Accent else Island.Raised2),
                    contentAlignment = Alignment.Center) {
                    if (p.ok) Icon(Icons.Filled.CheckCircle, null, tint = Island.Black, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.title, style = MaterialTheme.typography.titleSmall, color = if (p == step || p.ok) Island.Text else Island.Muted)
                    if (p == step) Text(p.why, style = MaterialTheme.typography.bodySmall, color = Island.Muted)
                }
            }
        }
        Spacer(Modifier.height(32.dp))
        PillButton("Allow", step.fix, Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        PillButton("Skip", { skipped.add(step.title) }, Modifier.fillMaxWidth(), primary = false)
        Spacer(Modifier.height(8.dp))
    }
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
    BackHandler(enabled = tab != Tab.Home) { tab = Tab.Home }

    Box(Modifier.fillMaxSize()) {
        AnimatedContent(tab, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) }, label = "tab") { t ->
            tabsState.SaveableStateProvider(t.name) {
                when (t) {
                    Tab.Home -> HomeTab(a, openEntry = { detail = it }, typeText = { typing = true }, showAll = { tab = Tab.History })
                    Tab.History -> HistoryTab(a, snackbar, scope, openEntry = { detail = it })
                    Tab.Settings -> SettingsTab(a)
                }
            }
        }
        NavPill(tab, { tab = it }, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp))
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp))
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
