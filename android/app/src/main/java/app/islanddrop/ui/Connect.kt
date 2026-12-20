package app.islanddrop.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import kotlinx.coroutines.delay

/** The app's icon, drawn: a black pill with a glowing dot on a dark tile. */
@Composable
private fun AppMark(size: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(Island.Raised)
        .border(1.dp, Island.Stroke, RoundedCornerShape(size * 0.28f)), contentAlignment = Alignment.Center) {
        Box(Modifier.width(size * 0.64f).height(size * 0.26f).clip(Island.Pill).background(Island.Black)
            .border(1.5.dp, Island.Accent, Island.Pill), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.padding(end = size * 0.1f).size(size * 0.1f).clip(CircleShape).background(Island.Accent))
        }
    }
}

/** One thing to say in the middle, one thing to do at the bottom. Scrolls when the text is set very large. */
@Composable
private fun StepPage(middle: @Composable ColumnScope.() -> Unit, bottom: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars).padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, content = middle)
        }
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, content = bottom)
    }
}

@Composable
private fun QuietButton(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).clip(Island.Pill).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = Island.Muted, style = MaterialTheme.typography.labelLarge)
    }
}

/** Before the phone is connected: one thing to do. */
@Composable
fun FirstRunScreen(a: MainActivity) {
    StepPage(middle = {
        AppMark(104.dp)
        Spacer(Modifier.height(36.dp))
        Text("Connect to your PC", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text("Scan the code your\nisland is showing.", color = Island.Muted, style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center)
    }) {
        PillButton("Scan code", { a.scan() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), icon = Glyphs.QrScan,
            enabled = !a.pairing.value)
        Spacer(Modifier.height(14.dp))
        Text("Same Wi-Fi. No account.", color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

/** After the code: looking for the PC, then "Connected" and the one permission that matters, asked for once. */
@Composable
fun ConnectedScreen(a: MainActivity, done: () -> Unit) {
    val version by IslandState.pairing.collectAsStateWithLifecycle()
    val link by IslandState.link.collectAsStateWithLifecycle()
    var found by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(link) { if (link != IslandState.Link.None) found = true }
    if (!found) {
        LookingScreen(a, done)
        return
    }

    val notify = remember(version) { a.permissions().first() }
    val pop = remember { Animatable(0.3f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)) }
    // Allowed just now: nothing left to ask.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(notify.ok, asked) { if (notify.ok && asked) done() }

    StepPage(middle = {
        Box(Modifier.size(100.dp).scale(pop.value).clip(CircleShape).background(Island.Green), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Check, null, tint = Island.OnGreen, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(30.dp))
        Text("Connected", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text("to ${a.prefs.pcName ?: "your PC"}", color = Island.Muted, style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center)
        if (!notify.ok) {
            Spacer(Modifier.height(36.dp))
            Row(Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(Island.Card).background(Island.Surface).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Notifications, null, tint = Island.Accent, modifier = Modifier.size(26.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("Know when files arrive,", style = MaterialTheme.typography.titleMedium)
                    Text("even with Island closed.", color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }) {
        if (notify.ok) PillButton("Done", done, Modifier.fillMaxWidth().heightIn(min = 56.dp))
        else {
            PillButton("Allow notifications", { asked = true; notify.fix() }, Modifier.fillMaxWidth().heightIn(min = 56.dp))
            Spacer(Modifier.height(6.dp))
            QuietButton("Not now", done)
        }
    }
}

/** Usually a second or two. When it isn't, the reasons it can be, in the order they are worth checking. */
@Composable
private fun LookingScreen(a: MainActivity, done: () -> Unit) {
    var slow by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(12_000L); slow = true }
    StepPage(middle = {
        Box(Modifier.size(100.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(64.dp), color = Island.Accent, trackColor = Island.Raised2, strokeWidth = 5.dp)
        }
        Spacer(Modifier.height(30.dp))
        Text("Looking for your PC", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        if (!slow) {
            Text("This takes a moment.", color = Island.Muted, style = MaterialTheme.typography.bodyLarge)
        } else {
            Text("Not found yet. Check these:", color = Island.Muted, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(22.dp))
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().clip(Island.Card).background(Island.Surface).padding(18.dp)) {
                Reason("Same Wi-Fi", "This phone and the PC have to be on the same one.")
                Spacer(Modifier.height(14.dp))
                Reason("Not a guest network", "Guest, office and campus Wi-Fi often keep devices apart. A phone's hotspot works.")
                Spacer(Modifier.height(14.dp))
                Reason("The newest code", "A new code replaces the old one. Scan the one on the island now.")
            }
        }
    }) {
        if (slow) {
            PillButton("Scan again", { a.scan() }, Modifier.fillMaxWidth().heightIn(min = 56.dp), icon = Glyphs.QrScan)
            Spacer(Modifier.height(6.dp))
            QuietButton("Keep looking in the background", done)
        }
    }
}

@Composable
private fun Reason(title: String, text: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(text, color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
}

/** Only when this phone can't scan (no Google Play services, no camera): the same code as a link. */
@Composable
fun PasteLinkDialog(a: MainActivity) {
    if (!a.pasteLink.value) return
    var link by rememberSaveable { mutableStateOf("") }
    val close = { a.pasteLink.value = false }
    AlertDialog(
        onDismissRequest = close, containerColor = Island.Surface,
        title = { ObscuredTouchGuard(); Text("Scanning isn't available") },
        text = {
            Column {
                Text("Read the island's code with another scanner and paste the link it shows here.", color = Island.Muted)
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = link, onValueChange = { link = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("island://…", color = Island.Faint) }, shape = Island.Tile,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Island.Accent, unfocusedBorderColor = Island.Stroke),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (link.isNotBlank()) { close(); a.pairWith(link) } }),
                )
            }
        },
        confirmButton = { TextButton({ close(); a.pairWith(link) }, enabled = link.isNotBlank()) { Text("Connect", color = Island.Accent) } },
        dismissButton = { TextButton(close) { Text("Cancel", color = Island.Muted) } },
    )
}
