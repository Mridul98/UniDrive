package app.unidrive.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.unidrive.R

// The UniDrive theme (design canvas "Theme: colour and type"): calm blue on soft grey, ink for the
// brand moments, and colour reserved for meaning (accounts, file types, status).
private val Light = lightColorScheme(
    primary = Color(0xFF2F5BEA), onPrimary = Color.White,
    primaryContainer = Color(0xFFEEF2FE), onPrimaryContainer = Color(0xFF1E40C8),
    secondary = Color(0xFF2F5BEA), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF2FE), onSecondaryContainer = Color(0xFF1E40C8),
    tertiary = Color(0xFF0F766E), onTertiary = Color.White,
    background = Color(0xFFF6F7FB), onBackground = Color(0xFF0E1525),
    surface = Color.White, onSurface = Color(0xFF0E1525), onSurfaceVariant = Color(0xFF5B6475),
    surfaceVariant = Color(0xFFEEF0F5),
    surfaceTint = Color.White,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFEEF0F5),
    outline = Color(0xFFD5DAE5), outlineVariant = Color(0xFFE3E6EE),
    error = Color(0xFFB42318), onError = Color.White, errorContainer = Color(0xFFFDECEC), onErrorContainer = Color(0xFF8F1D14),
    scrim = Color(0xFF0E1525),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF7C9BFF), onPrimary = Color(0xFF0B0F19),
    primaryContainer = Color(0xFF1F2A4D), onPrimaryContainer = Color(0xFFC9D5FF),
    secondary = Color(0xFF7C9BFF), onSecondary = Color(0xFF0B0F19),
    secondaryContainer = Color(0xFF1F2A4D), onSecondaryContainer = Color(0xFFC9D5FF),
    tertiary = Color(0xFF2DD4BF), onTertiary = Color(0xFF0B0F19),
    background = Color(0xFF0B0F19), onBackground = Color(0xFFE8EBF2),
    surface = Color(0xFF151B2B), onSurface = Color(0xFFE8EBF2), onSurfaceVariant = Color(0xFF9AA3B5),
    surfaceVariant = Color(0xFF222A3D),
    surfaceTint = Color(0xFF151B2B),
    surfaceContainerLowest = Color(0xFF151B2B), surfaceContainerLow = Color(0xFF151B2B), surfaceContainer = Color(0xFF151B2B),
    surfaceContainerHigh = Color(0xFF1B2234), surfaceContainerHighest = Color(0xFF222A3D),
    outline = Color(0xFF2E3850), outlineVariant = Color(0xFF222A3D),
    error = Color(0xFFF97066), onError = Color(0xFF0B0F19), errorContainer = Color(0xFF3A1A1C), onErrorContainer = Color(0xFFFFC9C4),
    scrim = Color.Black,
)

/** Colours Material has no slot for: status tones, the brand ink, and light or dark. */
@Immutable
data class UniColors(
    val dark: Boolean,
    val ink: Color,
    val okBg: Color, val okText: Color,
    val warnBg: Color, val warnText: Color,
    val badBg: Color, val badText: Color,
    val infoBg: Color, val infoText: Color,
    val danger: Color,
)
private val LightUni = UniColors(false, Color(0xFF0E1525), Color(0xFFE6F6F3), Color(0xFF0F766E), Color(0xFFFFF4E0), Color(0xFF7A4A00),
    Color(0xFFFDECEC), Color(0xFFB42318), Color(0xFFEEF2FE), Color(0xFF1E40C8), Color(0xFFD92D20))
private val DarkUni = UniColors(true, Color(0xFFE8EBF2), Color(0xFF12322E), Color(0xFF5EE0CC), Color(0xFF3A2A0E), Color(0xFFFFC46B),
    Color(0xFF3A1A1C), Color(0xFFFF9B91), Color(0xFF1F2A4D), Color(0xFFC9D5FF), Color(0xFFF97066))
val LocalUni = staticCompositionLocalOf { LightUni }

/** One colour per connected account, in the order they were added; the same order on every screen. */
private val LightAccounts = listOf(0xFF2F5BEA, 0xFFC2410C, 0xFF0F766E, 0xFF7C3AED, 0xFFDB2777, 0xFF0891B2, 0xFF65A30D, 0xFFB45309).map { Color(it) }
private val DarkAccounts = listOf(0xFF7C9BFF, 0xFFFB923C, 0xFF2DD4BF, 0xFFB79CFF, 0xFFF472B6, 0xFF22D3EE, 0xFFA3E635, 0xFFFBBF24).map { Color(it) }
val LocalAccountColors = staticCompositionLocalOf { LightAccounts }
@Composable fun accountColor(index: Int): Color = LocalAccountColors.current.let { it[((index % it.size) + it.size) % it.size] }

private val LightTypes = mapOf(
    "Images" to Color(0xFF0F766E), "Videos" to Color(0xFFC2410C), "Audio" to Color(0xFFDB2777),
    "Documents" to Color(0xFF2F5BEA), "Spreadsheets" to Color(0xFF15803D), "Presentations" to Color(0xFFB45309),
    "Archives" to Color(0xFF7C3AED), "Code" to Color(0xFFB42318), "Other" to Color(0xFF8A93A5),
)
private val DarkTypes = mapOf(
    "Images" to Color(0xFF2DD4BF), "Videos" to Color(0xFFFB923C), "Audio" to Color(0xFFF472B6),
    "Documents" to Color(0xFF7C9BFF), "Spreadsheets" to Color(0xFF4ADE80), "Presentations" to Color(0xFFFBBF24),
    "Archives" to Color(0xFFB79CFF), "Code" to Color(0xFFFF9B91), "Other" to Color(0xFF7A8499),
)

/** Per-file-type colours. */
val LocalCategoryColors = staticCompositionLocalOf { LightTypes }

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun variable(id: Int, w: Int) = Font(id, FontWeight(w), FontStyle.Normal, variationSettings = FontVariation.Settings(FontVariation.weight(w)))
/** Space Grotesk for titles: the brand voice. */
val Grotesk = FontFamily(listOf(500, 600, 700).map { variable(R.font.space_grotesk, it) })
/** Inter for everything people read. */
val Inter = FontFamily(listOf(400, 500, 600, 700).map { variable(R.font.inter, it) })

private val Types = Typography(
    displaySmall = TextStyle(fontFamily = Grotesk, fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineLarge = TextStyle(fontFamily = Grotesk, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = Grotesk, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    headlineSmall = TextStyle(fontFamily = Grotesk, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = Grotesk, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Inter, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = Inter, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
)

// Corners on an 8dp grid: 12 controls, 20 cards, 28 sheets and dialogs.
private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

enum class ThemeMode { System, Light, Dark }

@Composable
fun UniDriveTheme(mode: ThemeMode = ThemeMode.System, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.System -> isSystemInDarkTheme(); ThemeMode.Light -> false; ThemeMode.Dark -> true }
    // The status and navigation bar icons follow the app's own choice, not just the phone's setting.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) androidx.compose.runtime.SideEffect {
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(
        LocalCategoryColors provides (if (dark) DarkTypes else LightTypes),
        LocalAccountColors provides (if (dark) DarkAccounts else LightAccounts),
        LocalUni provides (if (dark) DarkUni else LightUni),
    ) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Types, shapes = Corners, content = content)
    }
}

// Buttons: 52dp tall (48dp touch target and then some), 14dp corners. Same call shape as Material's,
// so a screen just uses Button { } and OutlinedButton { }.
private val ButtonPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
private val ButtonShape = RoundedCornerShape(14.dp)

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.Button(
        onClick, modifier.heightIn(min = 52.dp), enabled, shape = ButtonShape, contentPadding = ButtonPadding,
        colors = if (danger) ButtonDefaults.buttonColors(containerColor = LocalUni.current.danger, contentColor = Color.White) else ButtonDefaults.buttonColors(),
        content = content,
    )

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.OutlinedButton(
        onClick, modifier.heightIn(min = 52.dp), enabled, shape = ButtonShape, contentPadding = ButtonPadding,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface),
        content = content,
    )

/** A smaller button for inside cards and rows. */
@Composable
fun SmallButton(onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val pad = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
    if (primary) androidx.compose.material3.Button(onClick, modifier.heightIn(min = 44.dp), enabled, shape = RoundedCornerShape(12.dp), contentPadding = pad, content = content)
    else androidx.compose.material3.OutlinedButton(
        onClick, modifier.heightIn(min = 44.dp), enabled, shape = RoundedCornerShape(12.dp), contentPadding = pad,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface),
        content = content,
    )
}
