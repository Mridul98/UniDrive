package app.unidrive.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The desktop app's tokens (desktop/src/renderer/src/styles.css), value for value, so both look like one product.
// page / surface / sidebar / ink / ink-2 / hair / accent / danger / track / sel
private val Light = lightColorScheme(
    primary = Color(0xFF257DE0), onPrimary = Color.White,
    primaryContainer = Color(0x1F257DE0), onPrimaryContainer = Color(0xFF257DE0),      // --sel
    secondary = Color(0xFF257DE0), onSecondary = Color.White,
    secondaryContainer = Color(0x1F257DE0), onSecondaryContainer = Color(0xFF257DE0),
    background = Color(0xFFF9F9F9), onBackground = Color(0xFF191919),
    surface = Color.White, onSurface = Color(0xFF191919), onSurfaceVariant = Color(0xFF666666),
    surfaceVariant = Color(0xFFECECEC),                                                 // --track
    surfaceTint = Color.White,                                                          // no purple wash on raised surfaces
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFECECEC),
    outline = Color(0xFFE4E4E4), outlineVariant = Color(0xFFE4E4E4),                    // --hair
    error = Color(0xFFDC3C3D), onError = Color.White,
)
private val Dark = darkColorScheme(
    primary = Color(0xFF338CED), onPrimary = Color.White,
    primaryContainer = Color(0x33338CED), onPrimaryContainer = Color(0xFF338CED),
    secondary = Color(0xFF338CED), onSecondary = Color.White,
    secondaryContainer = Color(0x33338CED), onSecondaryContainer = Color(0xFF338CED),
    background = Color(0xFF141414), onBackground = Color(0xFFEFEFEF),
    surface = Color(0xFF1E1E1E), onSurface = Color(0xFFEFEFEF), onSurfaceVariant = Color(0xFF9C9C9C),
    surfaceVariant = Color(0xFF2A2A2A),
    surfaceTint = Color(0xFF1E1E1E),
    surfaceContainerLowest = Color(0xFF1E1E1E), surfaceContainerLow = Color(0xFF1E1E1E), surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF1E1E1E), surfaceContainerHighest = Color(0xFF2A2A2A),
    outline = Color(0xFF2E2E2E), outlineVariant = Color(0xFF2E2E2E),
    error = Color(0xFFEB6263), onError = Color.White,
)

/** The sidebar tone (--sidebar): the bottom bar sits on it, as the desktop's sidebar does. */
val Color.Companion.SideBar: Color get() = Color(0xFFF0F0F0)
val DarkSideBar = Color(0xFF181818)

private val LightTypes = mapOf(
    "Images" to Color(0xFF257DE0), "Videos" to Color(0xFFF47230), "Audio" to Color(0xFF00B894),
    "Documents" to Color(0xFFF2A600), "Spreadsheets" to Color(0xFFEE7FAC), "Presentations" to Color(0xFF008A17),
    "Archives" to Color(0xFF6A4CE2), "Code" to Color(0xFFEC4647), "Other" to Color(0xFF8A8A8A),
)
private val DarkTypes = mapOf(
    "Images" to Color(0xFF338CED), "Videos" to Color(0xFFE76624), "Audio" to Color(0xFF00A888),
    "Documents" to Color(0xFFD28E05), "Spreadsheets" to Color(0xFFE24D8B), "Presentations" to Color(0xFF0AAC23),
    "Archives" to Color(0xFF9887EF), "Code" to Color(0xFFEB6263), "Other" to Color(0xFF7A7A7A),
)

/** Per-file-type colours (--c-*), which differ between light and dark on the desktop. */
val LocalCategoryColors = staticCompositionLocalOf { LightTypes }

// Compact, like the desktop (13px body, 17px headings, 550/650 weights).
private val Types = Typography(
    headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

// Corners: 6dp controls, 10dp cards and sheets, as on the desktop.
private val Corners = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(10.dp), extraLarge = RoundedCornerShape(14.dp),
)

@Composable
fun UniDriveTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalCategoryColors provides (if (dark) DarkTypes else LightTypes)) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Types, shapes = Corners, content = content)
    }
}

// Buttons: the desktop's are 6px-cornered rectangles, not Material's round pills. These keep the
// same call shape as Material's, so a screen just uses Button { } and OutlinedButton { }.
private val ButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.Button(onClick, modifier, enabled, shape = MaterialTheme.shapes.small, contentPadding = ButtonPadding, content = content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    androidx.compose.material3.OutlinedButton(
        onClick, modifier, enabled, shape = MaterialTheme.shapes.small, contentPadding = ButtonPadding,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        content = content,
    )
