package app.unidrive.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// The desktop app's tokens (desktop/src/renderer/src/styles.css), so both look like one product.
private val Light = lightColorScheme(
    primary = Color(0xFF257DE0), onPrimary = Color.White,
    background = Color(0xFFF9F9F9), surface = Color.White, onSurface = Color(0xFF191919),
    onSurfaceVariant = Color(0xFF666666), outline = Color(0xFFE4E4E4), error = Color(0xFFDC3C3D),
    surfaceVariant = Color(0xFFF0F0F0), primaryContainer = Color(0x1F257DE0), onPrimaryContainer = Color(0xFF257DE0),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF338CED), onPrimary = Color.White,
    background = Color(0xFF141414), surface = Color(0xFF1E1E1E), onSurface = Color(0xFFEFEFEF),
    onSurfaceVariant = Color(0xFF9C9C9C), outline = Color(0xFF2E2E2E), error = Color(0xFFEB6263),
    surfaceVariant = Color(0xFF181818), primaryContainer = Color(0x33338CED), onPrimaryContainer = Color(0xFF338CED),
)

val CategoryColors = mapOf(
    "Images" to Color(0xFF257DE0), "Videos" to Color(0xFFF47230), "Audio" to Color(0xFF00B894),
    "Documents" to Color(0xFFF2A600), "Spreadsheets" to Color(0xFFEE7FAC), "Presentations" to Color(0xFF008A17),
    "Archives" to Color(0xFF6A4CE2), "Code" to Color(0xFFEC4647), "Other" to Color(0xFF8A8A8A),
)

@Composable
fun UniDriveTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
