package app.islanddrop.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.Gallery
import app.islanddrop.IslandState
import app.islanddrop.MainActivity
import app.islanddrop.ReceivedHistory
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The photo under the finger and on its way up, and what became of the last one. */
@Stable
class FlickState {
    var photo by mutableStateOf<Gallery.Photo?>(null)
    var picture: ImageBitmap? = null
    var from = Rect.Zero
    var drag by mutableFloatStateOf(0f)
    val go = Animatable(0f)                                 // 0 under the finger, 1 inside the island
    var batch by mutableStateOf<String?>(null)
    var took by mutableIntStateOf(0)                        // counts the photos the island swallowed
    val gone = mutableStateListOf<Long>()
}

@Composable
fun rememberNewestPhotos(count: Int, access: Gallery.Access): List<Gallery.Photo>? {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(access) {
        val stop = if (access == Gallery.Access.None) ({}) else Gallery.watch(context) { version++ }
        onDispose { stop() }
    }
    val photos by produceState<List<Gallery.Photo>?>(null, version, access) {
        value = if (access == Gallery.Access.None) emptyList() else withContext(Dispatchers.IO) { Gallery.newest(context, count) }
    }
    return photos
}

/** Newest in front; flick one up and it flies into the phone's island. */
@Composable
fun NewestPhotos(a: MainActivity, photos: List<Gallery.Photo>, state: FlickState, link: IslandState.Link) {
    val shown = photos.filter { it.id !in state.gone }
    val pager = rememberPagerState { shown.size }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val context = LocalContext.current
    val latest by rememberUpdatedState(shown)

    fun send(photo: Gallery.Photo, picture: ImageBitmap?, from: Rect, speed: Float) {
        state.photo = photo
        state.picture = picture
        state.from = from
        scope.launch {
            val started = a.sendPhoto(photo.uri)
            val far = max(from.center.y + state.drag, 1f)
            // It keeps the finger's speed: a quick flick arrives sooner.
            val ms = if (speed > 1f) (far / speed * 1000f).coerceIn(150f, 300f) else 260f
            state.go.animateTo(1f, tween(ms.toInt(), easing = LinearEasing))
            state.took++
            state.batch = started
            val at = latest.indexOfFirst { it.id == photo.id }
            if (at in 0 until latest.size - 1) pager.animateScrollToPage(at + 1, animationSpec = tween(320))
            state.gone.add(photo.id)
            state.photo = null
            state.picture = null
            state.drag = 0f
            state.go.snapTo(0f)
        }
    }

    Column {
        Row(Modifier.padding(start = 28.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Newest", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text("All photos", color = Island.Accent, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.clip(Island.Pill).clickable(role = Role.Button) { a.pickPhotos() }.padding(horizontal = 12.dp, vertical = 14.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val w = min(maxWidth * 0.5f, 230.dp)
            val h = w * (128f / 104f)
            HorizontalPager(pager, pageSize = PageSize.Fixed(w), pageSpacing = w * (8f / 104f), beyondViewportPageCount = 1,
                // The pager may already count the next list while this is still the last one: a photo taken, deleted or sent.
                contentPadding = PaddingValues(horizontal = (maxWidth - w) / 2), key = { shown.getOrNull(it)?.id ?: "none $it" }) { i ->
                val photo = shown.getOrNull(i) ?: return@HorizontalPager
                val picture = rememberThumb(photo.uri, h)
                val pictureNow by rememberUpdatedState(picture)
                var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
                val step = with(density) { 56.dp.toPx() }
                val quick = with(density) { 700.dp.toPx() }
                Box(
                    Modifier.size(w, h)
                        .graphicsLayer {
                            val off = abs((pager.currentPage - i) + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
                            scaleX = 1f - 0.1f * off
                            scaleY = scaleX
                            alpha = if (state.photo?.id == photo.id) 0f else 1f - 0.35f * off
                        }
                        .onGloballyPositioned { place = it }
                        .clip(RoundedCornerShape(31.dp)).background(Island.Raised)
                        .semantics {
                            contentDescription = "Photo ${photo.name}"
                            customActions = listOf(CustomAccessibilityAction("Send to PC") {
                                val at = place
                                if (state.photo == null && at?.isAttached == true) send(photo, pictureNow, at.boundsInRoot(), 0f)
                                true
                            })
                        }
                        .clickable(onClickLabel = "Open") {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, photo.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                            }
                        }
                        .pointerInput(photo.id) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (state.photo != null || pager.currentPage != i) return@awaitEachGesture
                                // Only up is ours; sideways turns the row, down scrolls the page.
                                val first = awaitVerticalTouchSlopOrCancellation(down.id) { change, over -> if (over < 0) change.consume() } ?: return@awaitEachGesture
                                val at = place?.takeIf { it.isAttached }?.boundsInRoot() ?: return@awaitEachGesture
                                val speed = VelocityTracker()
                                state.from = at
                                state.picture = pictureNow
                                state.drag = 0f
                                state.photo = photo
                                val whole = verticalDrag(first.id) { change ->
                                    speed.addPosition(change.uptimeMillis, change.position)
                                    state.drag = (state.drag + change.positionChange().y).coerceAtMost(step * 0.3f)
                                    change.consume()
                                }
                                val v = speed.calculateVelocity().y
                                if (whole && state.drag < 0 && (state.drag < -step * 1.4f || (v < -quick && state.drag < -step * 0.25f))) {
                                    send(photo, pictureNow, at, -v)
                                } else {
                                    scope.launch {
                                        Animatable(state.drag).animateTo(0f, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMedium)) { state.drag = value }
                                        if (state.go.value == 0f) state.photo = null
                                    }
                                }
                            }
                        },
                ) {
                    if (picture != null) Image(picture, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
        }
        val hint by animateFloatAsState(if (state.photo == null) 1f else 0f, label = "hint")
        Row(Modifier.fillMaxWidth().padding(top = 18.dp).graphicsLayer { alpha = hint }, horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Glyphs.Up, null, tint = Island.Muted, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(7.dp))
            Text(if (link == IslandState.Link.None) "Flick up \u00b7 it goes when your PC is back" else "Flick up to send",
                color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** The other things to send, small: the photos are the point. */
@Composable
fun SendRow(a: MainActivity, typeText: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        SendRound("Photos", Glyphs.Photos) { a.pickPhotos() }
        SendRound("Files", Glyphs.Folder) { a.pickFiles() }
        SendRound("Paste", Glyphs.Paste) { a.pasteAndSend() }
        SendRound("Text", Glyphs.TextFields) { typeText() }
    }
}

@Composable
private fun SendRound(title: String, icon: ImageVector, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(Island.Raised), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Island.Accent, modifier = Modifier.size(23.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(title, color = Island.Muted, style = MaterialTheme.typography.labelMedium)
    }
}

/** One line of "Recent". */
@Composable
fun RecentRow(e: ReceivedHistory.Entry, pc: String, open: () -> Unit) {
    val there = e.sent && e.status == "delivered"
    val line = when {
        there -> "On $pc"
        e.sent -> sentState(e)
        else -> "From $pc \u00b7 ${ago(e.at)}"
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = open).padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        EntryThumb(e, 46.dp, corner = 12.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = MaterialTheme.typography.bodySmall, color = if (there) Island.Green else Island.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!e.sent || e.isText) {
            val context = LocalContext.current
            IconAction(Glyphs.Copy, "Copy", { EntryActions.copy(context, e) }, tint = Island.Muted)
        } else if (canTakeBack(e)) TakeBackButton(e)
    }
}

/** Asked once on Home, in words that say all of it. */
@Composable
fun AllowPhotosCard(allow: () -> Unit, close: () -> Unit) {
    IslandCard {
        Text("Flick photos to your PC", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text("Your newest photos show up here: swipe one up and it\u2019s on your PC. The last five also show on your PC\u2019s Phone page, on this Wi-Fi only. You can switch that off in Settings.",
            color = Island.Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Allow photos", allow)
            PillButton("Not now", close, primary = false)
        }
    }
}

/**
 * Over everything on Home: the island around the camera (which PC, is it there, how much is across), and the photo that is
 * held or flying into it. Measured in 1/208 of the screen's width, like the island the service shows.
 */
@Composable
fun FlickOverlay(state: FlickState, link: IslandState.Link) {
    val view = LocalView.current
    val density = LocalDensity.current
    val bar = WindowInsets.statusBars.getTop(density)
    val transfers by IslandState.transfers.collectAsStateWithLifecycle()
    val batches by IslandState.batches.collectAsStateWithLifecycle()
    val ended = state.batch?.let { batches[it]?.values?.firstOrNull() }
    val moving = state.batch?.let { b -> transfers.values.firstOrNull { it.batch == b && !it.finished } }
    val done = ended?.phase == IslandState.Phase.Done
    val failed = ended?.phase == IslandState.Phase.Failed || ended?.phase == IslandState.Phase.Cancelled
    LaunchedEffect(state.batch, ended != null) {
        val b = state.batch
        if (b != null && ended != null) { delay(1800); IslandState.forgetBatch(b); if (state.batch == b) state.batch = null }
    }
    val still = remember { Settings.Global.getFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val gulpClock = remember { Animatable(10f) }
    LaunchedEffect(state.took) {
        if (state.took > 0 && !still) { gulpClock.snapTo(0f); gulpClock.animateTo(1f, tween(1000, easing = LinearEasing)); gulpClock.snapTo(10f) }
    }
    val reach by animateFloatAsState(if (state.photo != null && state.drag < 0 || state.go.value > 0) 1f else 0f, tween(220), label = "reach")
    val tick by animateFloatAsState(if (done) 1f else 0f, spring(0.55f, Spring.StiffnessMediumLow), label = "tick")
    val part by animateFloatAsState(moving?.fraction ?: 0f, label = "part")
    val lifted by animateFloatAsState(if (state.photo != null) 1f else 0f, tween(160), label = "lifted")
    val pc = rememberVectorPainter(Glyphs.Pc)

    Box(Modifier.fillMaxSize().drawBehind {
        val across = kotlin.math.min(size.width, 480.dp.toPx())
        val u = across / 208f
        val cx = size.width / 2f
        val cut = view.rootWindowInsets?.displayCutout?.boundingRectTop?.takeIf { !it.isEmpty && abs(it.exactCenterX() - cx) < size.width * 0.1f }
        val cy = max(2.dp.toPx() + 9.5f * u, cut?.exactCenterY() ?: (bar / 2f))
        val photo = state.photo
        if (photo != null) {
            val k = state.go.value * state.go.value
            val s = k * k * (3f - 2f * k)
            val hw = lerp(state.from.width / 2f * (1f + 0.04f * lifted), 7f * u, s)
            val hh = lerp(state.from.height / 2f * (1f + 0.04f * lifted), 5f * u, s)
            val y = lerp(state.from.center.y + state.drag, cy, k)
            val x = lerp(state.from.center.x, cx, k)
            val rad = lerp(31.dp.toPx(), 4f * u, k)
            for (i in 1..4) drawRoundRect(Color.Black.copy(alpha = 0.13f * lifted * (1f - k)), Offset(x - hw - i * 3f, y - hh + 10f * density.density - i * 2f),
                Size(2 * hw + i * 6f, 2 * hh + i * 5f), CornerRadius(rad + i * 3f))
            photo(state.picture, x, y, hw, hh, rad)
        }
        val g = gulpClock.value
        val gulp = if (g < 5f) 7f * exp(-8f * g) * cos(15f * g) else 0f
        val w = (88f + 8f * reach + gulp) * u
        val h = (19f + 5f * reach + gulp * 0.45f) * u
        val top = cy - 9.5f * u
        val rim = lerp(Color.White.copy(alpha = 0.22f), Island.Accent.copy(alpha = 0.95f), reach)
        drawRoundRect(Color.Black, Offset(cx - w / 2, top), Size(w, h), CornerRadius(h / 2))
        drawRoundRect(rim, Offset(cx - w / 2, top), Size(w, h), CornerRadius(h / 2), style = Stroke(1.dp.toPx()))
        val mid = top + h / 2
        val icon = 10.5f * u
        translate(cx - 34f * u - icon / 2, mid - icon / 2) { with(pc) { draw(Size(icon, icon), colorFilter = ColorFilter.tint(Island.Text)) } }
        val right = Offset(cx + 33f * u, mid)
        when {
            tick > 0.02f -> {
                drawCircle(Island.Green, 5.2f * u * tick, right)
                val r = 2.4f * u * tick
                drawPath(Path().apply { moveTo(right.x - r, right.y); lineTo(right.x - r * 0.25f, right.y + r * 0.75f); lineTo(right.x + r, right.y - r * 0.7f) },
                    Color(0xFF04210C), style = Stroke(1.1f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            moving != null && moving.phase != IslandState.Phase.Waiting -> {
                drawCircle(Color.White.copy(alpha = 0.16f), 4.6f * u, right, style = Stroke(1.7f * u))
                drawArc(Island.Accent, -90f, 360f * part, false, Offset(right.x - 4.6f * u, right.y - 4.6f * u), Size(9.2f * u, 9.2f * u),
                    style = Stroke(1.7f * u, cap = StrokeCap.Round))
            }
            else -> drawCircle(if (failed) Island.Red else if (link == IslandState.Link.None) Island.Orange else Island.Green, 2.6f * u, right)
        }
    })
}

private fun DrawScope.photo(picture: ImageBitmap?, cx: Float, cy: Float, hw: Float, hh: Float, rad: Float) {
    if (picture == null) {
        drawRoundRect(Island.Raised, Offset(cx - hw, cy - hh), Size(2 * hw, 2 * hh), CornerRadius(rad))
        return
    }
    // Fills its frame, cut evenly on both sides.
    val k = max(2 * hw / picture.width, 2 * hh / picture.height)
    val sw = (2 * hw / k).toInt().coerceIn(1, picture.width)
    val sh = (2 * hh / k).toInt().coerceIn(1, picture.height)
    clipPath(Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(cx - hw, cy - hh, cx + hw, cy + hh, CornerRadius(rad))) }) {
        drawImage(picture, IntOffset((picture.width - sw) / 2, (picture.height - sh) / 2), IntSize(sw, sh),
            IntOffset((cx - hw).toInt(), (cy - hh).toInt()), IntSize((2 * hw).toInt() + 1, (2 * hh).toInt() + 1))
    }
}
