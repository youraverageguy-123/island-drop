package app.islanddrop.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Clicker
import kotlinx.coroutines.delay

/** Reacts when the finger touches, not when it lifts: a clicker must not feel late. */
@Composable
private fun Pad(label: String, color: Color, pressed: Color, corner: Dp, modifier: Modifier, touch: () -> Unit, content: @Composable () -> Unit) {
    var down by remember { mutableStateOf(false) }
    val k by animateFloatAsState(if (down) 0.985f else 1f, label = "press")
    val c by animateColorAsState(if (down) pressed else color, label = "color")
    Box(modifier.fillMaxWidth().scale(k).clip(RoundedCornerShape(corner)).background(c)
        .semantics { role = Role.Button; contentDescription = label; onClick { touch(); true } }
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown().consume()
                down = true
                touch()
                do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed })
                down = false
            }
        }, contentAlignment = Alignment.Center) { content() }
}

@Composable
fun ClickerScreen(tilts: Boolean, click: (Boolean) -> Unit, point: (Boolean) -> Unit, drag: (Float, Float) -> Unit, over: () -> Unit) {
    val show by Clicker.show.collectAsStateWithLifecycle()
    LaunchedEffect(show == null) { if (show == null) over() }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) { while (true) { now = SystemClock.elapsedRealtime(); delay(200) } }
    val s = ((now - (show?.since ?: now)) / 1000).coerceAtLeast(0)
    var on by remember { mutableStateOf(false) }
    val pad by animateColorAsState(if (on) Color(0xFF5A1616) else Island.Raised, label = "pad")

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(horizontal = 26.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60),
            fontSize = 64.sp, fontWeight = FontWeight.Light, color = Island.Text)
        Text(when {
            show?.lost == true -> "Your PC isn\u2019t here right now"
            show?.behind == true -> "Click the slideshow on your PC first"
            else -> "since you started"
        }, fontSize = 15.sp, color = if (show?.lost == true || show?.behind == true) Island.Orange else Island.Muted)
        Spacer(Modifier.height(26.dp))
        Pad("Next", Island.Accent, Color(0xFF8BE0FA), 44.dp, Modifier.weight(114f), { click(true) }) {
            Text("Next", fontSize = 38.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF06212B))
        }
        Spacer(Modifier.height(16.dp))
        Pad("Back", Island.Raised, Color(0xFF33333D), 30.dp, Modifier.weight(38f), { click(false) }) {
            Text("Back", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Island.Text)
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.fillMaxWidth().weight(86f).clip(RoundedCornerShape(40.dp)).background(pad)
            .semantics { contentDescription = "Hold to point" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    first.consume()
                    on = true
                    point(true)
                    drag(first.position.x / size.width, first.position.y / size.height)
                    try {
                        do {
                            val e = awaitPointerEvent()
                            e.changes.firstOrNull()?.let { drag(it.position.x / size.width, it.position.y / size.height) }
                        } while (e.changes.any { it.pressed })
                    } finally {
                        on = false
                        point(false)
                    }
                }
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(Color(0xFFFF2D2D)))
            Spacer(Modifier.height(18.dp))
            Text(if (!on) "Hold to point" else if (tilts) "Tilt to move it" else "Slide to move it", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Island.Text)
        }
    }
}
