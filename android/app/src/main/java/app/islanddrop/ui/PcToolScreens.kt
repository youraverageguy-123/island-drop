package app.islanddrop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.DoorNote
import app.islanddrop.core.Ticket
import kotlin.math.floor

private val Paper = Color.White
private val Print = Color(0xFF15171C)
private val Quiet = Color(0xFF5B6270)

/** The code of a ticket, as large as it gets: whole screen points for each of its dots, with the empty edge a scanner needs. */
@Composable
private fun Code(t: Ticket, modifier: Modifier = Modifier) {
    Canvas(modifier.aspectRatio(1f).semantics { contentDescription = "The code of your ticket" }) {
        val dot = floor(size.minDimension / (t.size + 8)).coerceAtLeast(1f)
        val left = floor((size.width - dot * t.size) / 2)
        val top = floor((size.height - dot * t.size) / 2)
        for (y in 0 until t.size) {
            var x = 0
            while (x < t.size) {
                if (!t.dark(x, y)) { x++; continue }
                val from = x
                while (x < t.size && t.dark(x, y)) x++
                drawRect(Color.Black, Offset(left + from * dot, top + y * dot), Size((x - from) * dot, dot))
            }
        }
    }
}

/** At the entrance: white paper, the code, when and which seat. Several are leafed through. */
@Composable
fun TicketScreen(all: List<Ticket>, first: Int, close: () -> Unit, remove: (Ticket) -> Unit) {
    val pages = rememberPagerState(initialPage = first.coerceIn(0, (all.size - 1).coerceAtLeast(0))) { all.size }
    var sure by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (all.size > 1) "Ticket ${pages.currentPage + 1} of ${all.size}" else "Your ticket", color = Island.Text,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconAction(Icons.Filled.Close, "Close", close)
        }
        HorizontalPager(pages, Modifier.fillMaxWidth().weight(1f), pageSpacing = 14.dp, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp),
            key = { all.getOrNull(it)?.key ?: it }) { i ->
            val t = all.getOrNull(i) ?: return@HorizontalPager
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Paper).verticalScroll(rememberScrollState())
                    .padding(vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (t.name.isNotEmpty()) Text(t.name, color = Print, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                        maxLines = 2, modifier = Modifier.padding(horizontal = 22.dp))
                    if (t.time.isNotEmpty()) Text(t.time, color = Quiet, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp, start = 22.dp, end = 22.dp))
                    Code(t, Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp))
                    if (t.seat.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {          // the line it is torn along
                            Canvas(Modifier.fillMaxWidth().height(24.dp)) {
                                drawLine(Color(0xFFC9CED8), Offset(26.dp.toPx(), size.height / 2), Offset(size.width - 26.dp.toPx(), size.height / 2), 1.5.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx())))
                                drawCircle(Color.Black, 12.dp.toPx(), Offset(0f, size.height / 2))
                                drawCircle(Color.Black, 12.dp.toPx(), Offset(size.width, size.height / 2))
                            }
                        }
                        Text(t.seat, color = Print, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 6.dp))
                    }
                }
            }
        }
        if (all.size > 1) Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            repeat(all.size) { i -> Box(Modifier.size(7.dp).clip(CircleShape).background(if (i == pages.currentPage) Island.Text else Island.Raised2)) }
        }
        val now = all.getOrNull(pages.currentPage)
        LaunchedEffect(now?.key) { sure = null }
        Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (now != null && sure == now.key) {
                PillButton("Keep it", { sure = null }, primary = false)
                Spacer(Modifier.size(10.dp))
                PillButton("Remove it", { remove(now) }, primary = false, color = Island.Red)
            } else PillButton("Remove", { sure = now?.key }, primary = false)
        }
    }
}

/** On Home, while there is one: the next ticket, one tap from its code. */
@Composable
fun TicketCard(all: List<Ticket>, open: (Ticket) -> Unit) {
    val t = all.firstOrNull() ?: return
    Row(Modifier.fillMaxWidth().clip(Island.Card).background(Island.Surface).clickable(onClickLabel = "Show the code") { open(t) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Code(t, Modifier.size(58.dp).clip(RoundedCornerShape(12.dp)).background(Paper))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(t.time.ifEmpty { "Your ticket" }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(listOf(t.seat, if (all.size > 1) "${all.size} tickets" else t.name).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { "Tap to show its code" },
                style = MaterialTheme.typography.bodySmall, color = Island.Muted, maxLines = 2)
        }
    }
}

private val Yellow = Color(0xFFFFE27A)
private val YellowInk = Color(0xFF3B3110)
const val NOTE_MOST = 90

/** The same yellow note as on the PC. What is written here stands on its locked screen a moment later. */
@Composable
fun NoteSheet(send: (String) -> Unit, close: () -> Unit) {
    val now by DoorNote.now.collectAsStateWithLifecycle()
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf((now?.text ?: "").let { TextFieldValue(it, TextRange(it.length)) }) }
    var going by rememberSaveable { mutableStateOf(false) }
    val lean = remember { Animatable(-7f) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { lean.animateTo(-1.6f, spring(dampingRatio = 0.42f, stiffness = 170f)) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(now) {
        if (now?.sent == true || now?.refused == true) going = false
        if (now?.sent == true) { kotlinx.coroutines.delay(1_100); close() }
        if (now == null) close()                                   // the PC has been unlocked: there is no note any more
    }
    LaunchedEffect(going) { if (going) { kotlinx.coroutines.delay(9_000); going = false; DoorNote.now.value = DoorNote.now.value?.copy(refused = true) } }      // no answer
    val clean = text.text.trim()
    val may = clean.isNotEmpty() && clean != now?.text && !going
    fun go() { if (may) { going = true; send(clean) } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)).clickable(interactionSource = null, indication = null, onClickLabel = "Close") { close() },
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Island.Surface)
            .pointerInput(Unit) { detectTapGestures { } }.navigationBarsPadding().imePadding().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Your note on the PC", style = MaterialTheme.typography.titleMedium)
            Box(Modifier.padding(vertical = 18.dp).widthIn(max = 300.dp).rotate(lean.value).fillMaxWidth().clip(RoundedCornerShape(5.dp)).background(Yellow)
                .padding(horizontal = 20.dp, vertical = 24.dp)) {
                BasicTextField(text, { v -> if (v.text.length <= NOTE_MOST || v.text.length < text.text.length) text = v.copy(text = v.text.replace('\n', ' ')) },
                    textStyle = TextStyle(color = YellowInk, fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium), cursorBrush = SolidColor(YellowInk),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { go() }), minLines = 3, maxLines = 5,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "What the note says" })
            }
            AnimatedVisibility(now?.refused == true && !going, enter = fadeIn(), exit = fadeOut()) {
                Text("Your PC couldn\u2019t change it. The old note still hangs there.", color = Island.Orange, style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
            }
            if (now?.sent == true) Text("It hangs on your PC now", color = Island.Green, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(vertical = 12.dp))
            else PillButton(if (going) "Changing it\u2026" else "Change it", ::go, enabled = may)
        }
    }
}
