package app.islanddrop.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.Stores
import app.islanddrop.core.Pretty
import kotlinx.coroutines.launch

private val LINK = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

/** One history item: a big preview, the details, and Copy / Open / Share / Delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailSheet(a: MainActivity, id: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by IslandState.history.collectAsStateWithLifecycle()
    val e = remember(version, id) { Stores.history(context).all().firstOrNull { it.id == id } }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmDelete by remember { mutableStateOf(false) }
    if (e == null) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val dismiss: () -> Unit = { scope.launch { sheet.hide() }.invokeOnCompletion { close() } }
    // Snackbars would sit behind the sheet's own window: short messages here are toasts.
    val say: (String) -> Unit = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }

    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Island.Surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().verticalScroll(rememberScrollState())) {
            when {
                e.isVisual -> {
                    val preview = rememberPreview(e.uri, e.mime)
                    if (preview != null) {
                        Image(preview, e.name, contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(Island.Card).background(Island.Black))
                    } else {
                        Box(Modifier.fillMaxWidth().height(280.dp).clip(Island.Card).background(Island.Black), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Island.Accent, strokeWidth = 2.dp)
                        }
                    }
                }
                e.isText -> Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(Island.Card).background(Island.Black).padding(16.dp)) {
                    SelectionContainer { Text(e.text!!, modifier = Modifier.verticalScroll(rememberScrollState())) }
                }
                else -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { EntryThumb(e, 120.dp, corner = 28.dp) }
            }
            Spacer(Modifier.height(16.dp))
            if (!e.isText) Text(e.name, style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull(
                if (e.sent) "Sent to PC · ${sentState(e)}" else "From your PC",
                if (e.isText) "${e.text!!.length} characters" else Pretty.bytes(e.size),
                ago(e.at),
                e.where?.let { "in $it" },
            ).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Island.Muted)
            Spacer(Modifier.height(18.dp))

            val canCopy = !e.sent || e.isText
            val isLink = e.text?.trim()?.let { LINK.matches(it) } == true
            val canOpen = (!e.sent && e.uri != null) || isLink
            if (e.sent && canTakeBack(e)) {
                PillButton("Take back from your PC", { EntryActions.takeBack(context, e); dismiss() }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (canCopy) PillButton("Copy", { EntryActions.copy(context, e); dismiss() }, Modifier.weight(1f), icon = Glyphs.Copy)
                if (canOpen) {
                    PillButton(if (isLink) "Open link" else "Open", {
                        scope.launch { if (!EntryActions.open(context, e)) say("That file was moved or deleted") }
                    }, Modifier.weight(1f), primary = !canCopy, icon = Glyphs.OpenInNew)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (canCopy) PillButton("Share", { EntryActions.share(context, e) }, Modifier.weight(1f), primary = false, icon = Icons.Filled.Share)
                PillButton(if (e.uri != null && !e.sent) "Delete" else "Remove", { confirmDelete = true }, Modifier.weight(1f),
                    primary = false, icon = Icons.Filled.Delete, color = Island.Red)
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (confirmDelete) {
        val file = e.uri != null && !e.sent
        AlertDialog(
            onDismissRequest = { confirmDelete = false }, containerColor = Island.Surface,
            title = { ObscuredTouchGuard(); Text(if (file) "Delete ${e.name}?" else "Remove from the list?") },
            text = { Text(if (file) "It's deleted from ${e.where ?: "the phone"}. This can't be undone." else "Nothing else is touched.",
                color = Island.Muted) },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    scope.launch {
                        if (file) {
                            if (EntryActions.deleteFile(context, e)) dismiss()
                            else say("Island can't delete this one · delete it in My Files")
                        } else {
                            EntryActions.remove(context, e)
                            dismiss()
                        }
                    }
                }) { Text(if (file) "Delete" else "Remove", color = Island.Red) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel", color = Island.Muted) } },
        )
    }
}

/** Type a note or a link and send it to the PC (it lands on the PC's clipboard). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypeTextSheet(a: MainActivity, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet, containerColor = Island.Surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).imePadding().navigationBarsPadding()) {
            Text("Send text to your PC", style = MaterialTheme.typography.titleLarge)
            Text("It lands on the PC's clipboard, ready to paste.", color = Island.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).focusRequester(focus),
                placeholder = { Text("A note, a link, a code…", color = Island.Faint) }, shape = Island.Tile,
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Island.Accent, unfocusedBorderColor = Island.Stroke),
            )
            Spacer(Modifier.height(14.dp))
            PillButton("Send", {
                a.sendText(text)
                scope.launch { sheet.hide() }.invokeOnCompletion { close() }
            }, Modifier.fillMaxWidth(), icon = Icons.AutoMirrored.Filled.Send, enabled = text.isNotBlank())
            Spacer(Modifier.height(20.dp))
        }
    }
}
