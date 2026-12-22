package app.islanddrop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.islanddrop.Scan
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun photo(file: File?, side: Int): ImageBitmap? {
    val picture by produceState<ImageBitmap?>(null, file) {
        value = file?.let { withContext(Dispatchers.IO) { runCatching { Scan.photo(it, side).asImageBitmap() }.getOrNull() } }
    }
    return picture
}

/** The pages so far, over the last photo: one more, or off to the PC. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanSheet(pages: List<File>, making: Boolean, add: () -> Unit, send: () -> Unit, cancel: () -> Unit, drop: ((File) -> Unit)? = null) {
    val last = photo(pages.lastOrNull(), 1400)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (last != null) Image(last, "The last page", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(bottom = 220.dp))
    }
    ModalBottomSheet(onDismissRequest = cancel, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Island.Surface, scrimColor = Color.Black.copy(alpha = 0.35f)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text(if (pages.isEmpty()) "No page yet" else "${pages.size} page${if (pages.size == 1) "" else "s"}", style = MaterialTheme.typography.titleLarge)
            if (drop != null) Text(if (pages.isEmpty()) "Scan the page in your camera and save it. It shows up here by itself." else "Tap a page to leave it out. It stays in your gallery.",
                style = MaterialTheme.typography.bodyMedium, color = Island.Muted, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(14.dp))
            val list = rememberLazyListState()
            LaunchedEffect(pages.size) { if (pages.isNotEmpty()) list.animateScrollToItem(pages.size - 1) }
            LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(pages, key = { _, f -> f.name }) { i, f ->
                    val small = photo(f, 240)
                    Box(Modifier.size(62.dp, 86.dp).clip(RoundedCornerShape(10.dp)).background(Island.Raised)
                        .then(if (drop != null) Modifier.clickable(enabled = !making, onClickLabel = "Leave this page out") { drop(f) } else Modifier)) {
                        if (small != null) Image(small, "Page ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PillButton(if (pages.isEmpty()) "Open the camera" else "Add a page", { if (!making) add() }, Modifier.weight(1f), primary = pages.isEmpty())
                if (pages.isNotEmpty()) PillButton(if (!making) "Send to PC" else if (pages.size > 1) "Making one PDF\u2026" else "Getting it ready\u2026", send, Modifier.weight(1f))
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}
