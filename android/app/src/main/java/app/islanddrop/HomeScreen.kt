package app.islanddrop

import android.app.KeyguardManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.Surface

/** May the island come out right now? */
object HomeScreen {
    /** Screen on and unlocked. */
    fun inUse(context: Context): Boolean = context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Over any app, with the phone unlocked and upright: on its side the camera is elsewhere, and there is a video or a game. */
    fun showCardNow(context: Context): Boolean = Settings.canDrawOverlays(context) && inUse(context) &&
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation == Surface.ROTATION_0
}
