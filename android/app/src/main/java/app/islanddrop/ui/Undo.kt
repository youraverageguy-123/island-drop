package app.islanddrop.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.islanddrop.ReceivedHistory
import app.islanddrop.core.UndoOffer
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Lives as long as the app: turning the phone or changing tabs doesn't end an Undo. */
object Undos {
    private val main = Handler(Looper.getMainLooper())
    fun later(ms: Long, then: () -> Unit) { main.postDelayed(then, ms) }

    val history = UndoOffer<ReceivedHistory.Entry>(SystemClock::uptimeMillis, ::later)

    /** Six seconds, or longer for who asked Android for more time to act. */
    fun time(context: Context): Long = context.getSystemService(AccessibilityManager::class.java)
        ?.getRecommendedTimeoutMillis(6000, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)?.toLong() ?: 6000L
}

/** "6 removed · the files stay", and Undo with a ring that runs out. */
@Composable
fun <T> UndoPill(state: UndoOffer.State<T>?, says: (List<T>) -> String, undo: () -> Unit, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(state) }
    if (state != null) last = state
    AnimatedVisibility(state != null, modifier, enter = fadeIn(tween(300)) + slideInVertically(tween(300, easing = EaseOutCubic)) { it / 2 },
        exit = fadeOut(tween(220)) + slideOutVertically(tween(220)) { it / 2 }) {
        val s = last ?: return@AnimatedVisibility
        Row(Modifier.padding(horizontal = 16.dp).clip(Island.Pill).background(Island.Raised2).border(1.dp, Color(0xFF363641), Island.Pill)
            .padding(start = 22.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(says(s.items), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite })
            Spacer(Modifier.width(20.dp))
            Row(Modifier.clip(Island.Pill).background(Color(0xFF173B49)).clickable(enabled = state != null, role = Role.Button, onClick = undo)
                .heightIn(min = 40.dp).padding(start = 13.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                var left by remember(s) { mutableFloatStateOf(1f) }
                LaunchedEffect(s) {
                    while (left > 0f) withFrameMillis { left = (1f - (SystemClock.uptimeMillis() - s.since).toFloat() / s.lasts).coerceIn(0f, 1f) }
                }
                Canvas(Modifier.size(20.dp)) {
                    val w = 2.dp.toPx()
                    drawArc(Island.Accent, -90f, 360f * left, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w),
                        style = Stroke(w, cap = StrokeCap.Round))
                }
                Spacer(Modifier.width(8.dp))
                Text("Undo", color = Island.Accent, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** How a row goes and comes back. Slide: to the left, one after another. Shut: it was swiped away, only its place closes. Fade: its picture flies. */
enum class RowMove { Slide, Shut, Fade }

/** The rows that are on their way out or back in, by key. A row on its way out is still drawn until it is gone. */
class RowLives(private val scope: CoroutineScope) {
    data class Life(val move: RowMove, val leaving: Boolean, val order: Int)

    private val _now = mutableStateMapOf<String, Life>()
    val now: Map<String, Life> get() = _now
    fun leaving(key: String) = _now[key]?.leaving == true

    /** order: a row's turn, 0 first. */
    fun start(keys: List<String>, move: RowMove, leaving: Boolean, order: (Int) -> Int = { it }) {
        val new = keys.mapIndexed { i, k -> k to Life(move, leaving, order(i).coerceIn(0, 10)) }
        _now.putAll(new)
        val last = new.maxOfOrNull { it.second.order } ?: return
        scope.launch {
            delay(40L + when {
                move == RowMove.Shut -> 400
                move == RowMove.Slide -> 480 + 50 * last
                leaving -> 420 + 70 * last
                else -> 490 + 60 * last
            })
            for ((k, l) in new) if (_now[k] === l) _now.remove(k)
        }
    }
}

/**
 * How a row of a list moves by itself. While others leave or come back it follows them at once; one animation always
 * stays on, or the list forgets the row and fades it in again as a new one afterwards.
 */
fun Modifier.listMoves(list: LazyItemScope, lives: RowLives): Modifier = with(list) {
    if (lives.now.isEmpty()) animateItem() else animateItem(fadeInSpec = snap(), placementSpec = null, fadeOutSpec = null)
}

@Composable
fun Modifier.rowLife(life: RowLives.Life?, shape: Shape): Modifier {
    if (life == null) return this
    val away = remember(life) { Animatable(if (life.leaving) 0f else 1f) }                                       // 1: not to be seen
    val shut = remember(life) { Animatable(if (life.leaving || life.move == RowMove.Fade) 0f else 1f) }          // 1: takes no room
    LaunchedEffect(life) {
        val n = life.order
        when {
            life.move == RowMove.Shut && life.leaving -> shut.animateTo(1f, tween(280, 120, FastOutSlowInEasing))
            life.move == RowMove.Fade && life.leaving -> away.animateTo(1f, tween(160, 70 * n))
            life.move == RowMove.Fade -> away.animateTo(0f, tween(180, 310 + 60 * n))
            life.leaving -> {
                launch { away.animateTo(1f, tween(280, 45 * n, FastOutSlowInEasing)) }
                shut.animateTo(1f, tween(260, 200 + 45 * n, FastOutSlowInEasing))
            }
            else -> {
                launch { away.animateTo(0f, tween(340, 140 + 50 * n, EaseOutCubic)) }
                shut.animateTo(0f, tween(260, 30 * n, FastOutSlowInEasing))
            }
        }
    }
    val slide = life.move != RowMove.Fade
    return (if (life.move == RowMove.Shut) clip(shape) else this).layout { m, c ->
        val p = m.measure(c)
        layout(p.width, (p.height * (1f - shut.value)).roundToInt()) {
            p.placeWithLayer(0, 0) {
                alpha = 1f - away.value
                if (slide) translationX = -90.dp.toPx() * away.value
            }
        }
    }
}
