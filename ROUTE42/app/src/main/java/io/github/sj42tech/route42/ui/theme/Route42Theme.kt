package io.github.sj42tech.route42.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val Route42LightColors = lightColorScheme(
    primary = Color(0xFF075F59),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF335D59),
    onSecondary = Color(0xFF00293A),
    tertiary = Color(0xFF5A4CC9),
    background = Color(0xFFF7F9F8),
    onBackground = Color(0xFF171B27),
    surface = Color(0xFFF7F9F8),
    onSurface = Color(0xFF171B27),
    surfaceVariant = Color(0xFFDFEAE6),
    onSurfaceVariant = Color(0xFF454B5C),
    outline = Color(0xFF60716C),
    outlineVariant = Color(0xFFCEDAD5),
    secondaryContainer = Color(0xFFDCECE5),
    onSecondaryContainer = Color(0xFF16483C),
    surfaceContainerHigh = Color(0xFFEDF3EF),
)

private val Route42DarkColors = darkColorScheme(
    primary = Color(0xFF77E4C2),
    onPrimary = Color(0xFF00382D),
    secondary = Color(0xFF97D5BE),
    onSecondary = Color(0xFF003545),
    tertiary = Color(0xFFC5B7FF),
    background = Color(0xFF101716),
    onBackground = Color(0xFFECF5F1),
    surface = Color(0xFF101716),
    onSurface = Color(0xFFE6F1FF),
    surfaceVariant = Color(0xFF22312D),
    onSurfaceVariant = Color(0xFFB5C9C1),
    outline = Color(0xFF859A90),
    outlineVariant = Color(0xFF30423D),
    secondaryContainer = Color(0xFF223C34),
    onSecondaryContainer = Color(0xFFBFE9DB),
    surfaceContainerHigh = Color(0xFF1C2A26),
)

@Composable
fun Route42Theme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) Route42DarkColors else Route42LightColors
    val view = LocalView.current

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            window.statusBarColor = Color.Transparent.toArgb()
            window.navigationBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
