package app.islanddrop

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.islanddrop.ui.IslandTheme
import app.islanddrop.ui.NoteSheet
import app.islanddrop.ui.TicketScreen

/** A ticket at the entrance: bright, and awake until it is put away. */
class TicketActivity : ComponentActivity() {
    private val wanted = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        wanted.value = intent.getStringExtra(IslandService.EXTRA_ID) ?: ""
        if (Tickets.load(this).isEmpty()) return finish()
        setContent {
            IslandTheme {
                val all by Tickets.all.collectAsStateWithLifecycle()
                val list = all.orEmpty()
                if (list.isNotEmpty()) key(wanted.value) {
                    TicketScreen(list, list.indexOfFirst { it.key == wanted.value }, ::finish) { t ->
                        Tickets.drop(this, t.key)
                        if (Tickets.all.value.isNullOrEmpty()) finish()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        wanted.value = intent.getStringExtra(IslandService.EXTRA_ID) ?: ""
    }

    companion object {
        fun open(context: Context, key: String): Intent = Intent(context, TicketActivity::class.java).putExtra(IslandService.EXTRA_ID, key)
    }
}

/** What the note on the locked PC says can be changed from here, as long as it hangs there. */
class NoteActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val now = DoorNote.now.value ?: return finish()
        DoorNote.now.value = now.copy(sent = false, refused = false)
        setContent { IslandTheme { NoteSheet({ text -> DoorNote.change?.invoke(text) ?: finish() }, ::finish) } }
    }
}
