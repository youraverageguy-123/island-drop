package app.islanddrop.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The Island look: black, pills and the island's accent, dark always. */
object Island {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF111115)
    val Raised = Color(0xFF1C1C22)
    val Raised2 = Color(0xFF26262E)
    val Stroke = Color(0xFF2A2A33)
    val Text = Color(0xFFF4F4F6)
    val Muted = Color(0xFF9B9BA5)
    val Faint = Color(0xFF85858F)   // placeholders and fine print: 4.5:1 on black
    val Accent = Color(0xFF4CC9F0)
    val OnAccent = Color(0xFF031018)
    val Green = Color(0xFF30D158)
    val OnGreen = Color(0xFF04210C)
    val Orange = Color(0xFFFF9F0A)
    val Red = Color(0xFFFF453A)

    val Pill = RoundedCornerShape(999.dp)
    val Card = RoundedCornerShape(24.dp)
    val Tile = RoundedCornerShape(16.dp)
}

private val scheme = darkColorScheme(
    primary = Island.Accent,
    onPrimary = Island.OnAccent,
    primaryContainer = Island.Raised2,
    onPrimaryContainer = Island.Text,
    secondary = Island.Accent,
    onSecondary = Island.OnAccent,
    secondaryContainer = Island.Raised2,
    onSecondaryContainer = Island.Text,
    background = Island.Black,
    onBackground = Island.Text,
    surface = Island.Black,
    onSurface = Island.Text,
    surfaceVariant = Island.Raised,
    onSurfaceVariant = Island.Muted,
    surfaceContainer = Island.Surface,
    surfaceContainerLow = Island.Surface,
    surfaceContainerHigh = Island.Raised,
    surfaceContainerHighest = Island.Raised2,
    surfaceContainerLowest = Island.Black,
    outline = Island.Stroke,
    outlineVariant = Island.Stroke,
    error = Island.Red,
    onError = Island.Text,
)

private val type = Typography(
    displaySmall = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp),
)

@Composable
fun IslandTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = scheme,
        typography = type,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(10.dp),
            small = RoundedCornerShape(14.dp),
            medium = RoundedCornerShape(20.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(32.dp),
        ),
    ) {
        // Text and icons that don't set a colour take it from here. Without a Surface or Scaffold this would be
        // black, invisible on Island's black background.
        CompositionLocalProvider(LocalContentColor provides Island.Text, content = content)
    }
}
