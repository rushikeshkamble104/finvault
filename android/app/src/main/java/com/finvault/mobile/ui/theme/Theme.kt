package com.finvault.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Royal Maroon & Champagne Gold palette matching FinVault Desktop & Web
val MaroonPrimary = Color(0xFF9E2A47)
val MaroonBright = Color(0xFFC63A5D)
val MaroonLight = Color(0xFF8A1F3A)
val GoldAccent = Color(0xFFD8B168)
val GoldLight = Color(0xFFB5842A)

// Semantic financial colors (kept distinct from brand maroon)
val ProfitGreen = Color(0xFF3CC38C)
val ProfitGreenLight = Color(0xFF117A4F)
val Emerald500 = ProfitGreen
val Emerald600 = ProfitGreenLight
val Emerald400 = ProfitGreen
val Rose500 = Color(0xFFF0607D)
val Amber500 = GoldAccent
val Indigo500 = Color(0xFF8E63C9)
val Sky500 = Color(0xFF5FA8D3)

private val FinVaultDark = darkColorScheme(
    primary = MaroonBright,
    onPrimary = Color(0xFFFFF8F2),
    secondary = GoldAccent,
    onSecondary = Color(0xFF1E0912),
    tertiary = GoldAccent,
    background = Color(0xFF13080D),      // deep velvet burgundy
    onBackground = Color(0xFFF7ECE6),    // warm ivory
    surface = Color(0xFF1D0E14),         // maroon charcoal surface
    onSurface = Color(0xFFF7ECE6),
    surfaceVariant = Color(0xFF2B141D),  // elevated wine
    onSurfaceVariant = Color(0xFFC7AAB4),
    outline = Color(0xFF4A2533),
    error = Rose500,
)

private val FinVaultLight = lightColorScheme(
    primary = MaroonLight,
    onPrimary = Color.White,
    secondary = GoldLight,
    onSecondary = Color.White,
    tertiary = GoldLight,
    background = Color(0xFFFBF7F2),      // warm alabaster
    onBackground = Color(0xFF231018),
    surface = Color.White,
    onSurface = Color(0xFF231018),
    surfaceVariant = Color(0xFFF4EAE4),
    onSurfaceVariant = Color(0xFF6B4D58),
    outline = Color(0xFFDFC7C1),
    error = Color(0xFFBA1E3F),
)

@Composable
fun FinVaultTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) FinVaultDark else FinVaultLight,
        content = content,
    )
}
