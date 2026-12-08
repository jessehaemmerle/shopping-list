package at.example.einkauf.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Contrast ≥ 4.5:1 for text on surfaces (SPEC §7 Barrierefreiheit): dark green on white is 8.9:1.
private val Light = lightColorScheme(
    primary = Color(0xFF1B5E20),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF0A2E0D),
    secondary = Color(0xFF37474F),
    onSecondary = Color.White,
    error = Color(0xFFB3261E),
    surface = Color(0xFFFFFBFE),
    onSurface = Color(0xFF1C1B1F),
    onSurfaceVariant = Color(0xFF45464F),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA5D6A7),
    onPrimary = Color(0xFF0A2E0D),
    primaryContainer = Color(0xFF2E7D32),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFB0BEC5),
    onSecondary = Color(0xFF102027),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFE6E1E5),
    onSurfaceVariant = Color(0xFFC9C5D0),
)

@Composable
fun EinkaufTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
