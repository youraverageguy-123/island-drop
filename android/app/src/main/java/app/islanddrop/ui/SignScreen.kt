package app.islanddrop.ui

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Sign
import kotlinx.coroutines.delay

private val Paper = Color(0xFFF7F8FA)
private val InkBlue = Color(0xFF22314F)              // as the PC draws it

/** A sheet of paper to write on. The PC shows the ink while it is written. */
@OptIn(ExperimentalComposeUiApi::class)      // the places between two frames (historical)
@Composable
fun SignScreen(id: String, begun: () -> Unit, done: () -> Unit, over: (sent: Boolean) -> Unit) {
    val now by Sign.now.collectAsStateWithLifecycle()
    val mine = now?.takeIf { it.id == id }
    LaunchedEffect(mine == null, mine?.sent) {
        if (mine == null) over(false)
        else if (mine.sent) { delay(450); over(true) }
    }
    var tick by remember(id) { mutableIntStateOf(0) }                 // the pen is no state of its own: this redraws it
    val written = tick >= 0 && !Sign.pen.empty
    val busy = mine?.done == true
    val upright = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(16.dp)) {
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(26.dp)).background(Paper), contentAlignment = Alignment.Center) {
            if (!written) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Sign here", fontSize = 24.sp, fontWeight = FontWeight.Medium, color = Color(0xFF6A7487))
                if (upright) Text("Turn your phone for more room", fontSize = 15.sp, color = Color(0xFF6A7487), modifier = Modifier.padding(top = 6.dp))
            }
            Canvas(Modifier.fillMaxSize().systemGestureExclusion()
                .semantics { contentDescription = "Write your signature here" }
                .pointerInput(id, busy) {
                    if (busy) return@pointerInput
                    awaitEachGesture {
                        val first = awaitFirstDown()
                        val unit = minOf(size.width, size.height).toFloat().coerceAtLeast(1f)
                        val wide = size.width / unit
                        val high = size.height / unit
                        fun x(o: Offset) = (o.x / unit).coerceIn(0f, wide)
                        fun y(o: Offset) = (o.y / unit).coerceIn(0f, high)
                        first.consume()
                        begun()
                        Sign.pen.down(x(first.position), y(first.position), first.uptimeMillis)
                        tick++
                        try {
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break     // the hand's heel doesn't write
                                for (h in c.historical) Sign.pen.move(x(h.position), y(h.position), h.uptimeMillis)
                                Sign.pen.move(x(c.position), y(c.position), c.uptimeMillis)
                                c.consume()
                                tick++
                                Sign.wrote()
                                if (!c.pressed) break
                            }
                        } finally {
                            Sign.pen.up()
                            tick++
                            Sign.wrote()
                        }
                    }
                }) {
                val unit = size.minDimension
                val low = size.height * 0.74f
                drawLine(Color(0xFFCBD1DB), Offset(size.width * 0.07f, low), Offset(size.width * 0.93f, low), 1.5.dp.toPx())
                if (tick < 0) return@Canvas
                for (l in Sign.pen.lines) {
                    val d = l.data
                    if (l.size == 3) drawCircle(InkBlue, d[2] * unit / 2, Offset(d[0] * unit, d[1] * unit))
                    for (i in 3 until l.size step 3) drawLine(InkBlue, Offset(d[i - 3] * unit, d[i - 2] * unit), Offset(d[i] * unit, d[i + 1] * unit),
                        (d[i - 1] + d[i + 2]) * unit / 2, StrokeCap.Round)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton("Clear", { Sign.wipe(); tick++ }, primary = false, enabled = written && !busy)
            Text(when {
                mine?.sent == true -> "On your PC"
                mine?.lost == true -> "Your PC isn\u2019t here right now"
                busy -> "Sending\u2026"
                else -> ""
            }, fontSize = 15.sp, color = if (mine?.sent == true) Island.Green else if (mine?.lost == true) Island.Orange else Island.Muted,
                textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
            PillButton("Done", done, enabled = written && !busy)
        }
    }
}
