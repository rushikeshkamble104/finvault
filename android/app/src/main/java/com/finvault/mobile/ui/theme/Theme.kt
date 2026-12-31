package com.finvault.mobile.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Default Royal Maroon & Champagne Gold palette matching FinVault Desktop & Web
val MaroonPrimary = Color(0xFF9E2A47)
val MaroonBright = Color(0xFFC63A5D)
val MaroonLight = Color(0xFF8A1F3A)
val GoldAccent = Color(0xFFD8B168)
val GoldLight = Color(0xFFB5842A)

// Semantic financial colors (kept distinct across all palettes)
val ProfitGreen = Color(0xFF3CC38C)
val ProfitGreenLight = Color(0xFF117A4F)
val Emerald500 = ProfitGreen
val Emerald600 = ProfitGreenLight
val Emerald400 = ProfitGreen
val Rose500 = Color(0xFFF0607D)
val Amber500 = GoldAccent
val Indigo500 = Color(0xFF8E63C9)
val Sky500 = Color(0xFF5FA8D3)

enum class AppPalette(val id: String, val label: String, val swatchHex: Long) {
    MAROON("maroon", "Royal Maroon", 0xFF7B1E34),
    EMERALD("emerald", "Emerald Jade", 0xFF0F6B4E),
    SAPPHIRE("sapphire", "Midnight Sapphire", 0xFF1D4E89),
    PLUM("plum", "Imperial Plum", 0xFF5B2A75),
    AMBER("amber", "Obsidian Amber", 0xFF9A5B13),
    SLATE("slate", "Crimson Slate", 0xFF394B59);

    companion object {
        fun fromId(raw: String?): AppPalette =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: MAROON
    }
}

private fun darkPaletteScheme(palette: AppPalette): ColorScheme = when (palette) {
    AppPalette.MAROON -> darkColorScheme(
        primary = MaroonBright, onPrimary = Color(0xFFFFF8F2),
        secondary = GoldAccent, onSecondary = Color(0xFF1E0912), tertiary = GoldAccent,
        background = Color(0xFF13080D), onBackground = Color(0xFFF7ECE6),
        surface = Color(0xFF1D0E14), onSurface = Color(0xFFF7ECE6),
        surfaceVariant = Color(0xFF2B141D), onSurfaceVariant = Color(0xFFC7AAB4),
        outline = Color(0xFF4A2533), error = Rose500,
    )
    AppPalette.EMERALD -> darkColorScheme(
        primary = Color(0xFF229A73), onPrimary = Color(0xFFF2FBF7),
        secondary = GoldAccent, onSecondary = Color(0xFF0E1F18), tertiary = GoldAccent,
        background = Color(0xFF0A120F), onBackground = Color(0xFFEEF6F2),
        surface = Color(0xFF12201B), onSurface = Color(0xFFEEF6F2),
        surfaceVariant = Color(0xFF182B24), onSurfaceVariant = Color(0xFFB2CAC0),
        outline = Color(0xFF2B4A3E), error = Rose500,
    )
    AppPalette.SAPPHIRE -> darkColorScheme(
        primary = Color(0xFF4B86D4), onPrimary = Color(0xFFF4F8FE),
        secondary = Color(0xFFD9B66C), onSecondary = Color(0xFF0F1A2C), tertiary = Color(0xFFD9B66C),
        background = Color(0xFF0A0F18), onBackground = Color(0xFFEEF3FA),
        surface = Color(0xFF131C2D), onSurface = Color(0xFFEEF3FA),
        surfaceVariant = Color(0xFF1A263C), onSurfaceVariant = Color(0xFFB4C3D9),
        outline = Color(0xFF344B72), error = Rose500,
    )
    AppPalette.PLUM -> darkColorScheme(
        primary = Color(0xFF9E5CC2), onPrimary = Color(0xFFFAF5FD),
        secondary = Color(0xFFDFB974), onSecondary = Color(0xFF22132B), tertiary = Color(0xFFDFB974),
        background = Color(0xFF110B15), onBackground = Color(0xFFF5EFF9),
        surface = Color(0xFF1D1324), onSurface = Color(0xFFF5EFF9),
        surfaceVariant = Color(0xFF271A31), onSurfaceVariant = Color(0xFFC5B3D1),
        outline = Color(0xFF4F3462), error = Rose500,
    )
    AppPalette.AMBER -> darkColorScheme(
        primary = Color(0xFFD48C32), onPrimary = Color(0xFF1E1306),
        secondary = Color(0xFFE5C072), onSecondary = Color(0xFF1E1306), tertiary = Color(0xFFE5C072),
        background = Color(0xFF120E0A), onBackground = Color(0xFFF8F2E8),
        surface = Color(0xFF1F1811), onSurface = Color(0xFFF8F2E8),
        surfaceVariant = Color(0xFF292017), onSurfaceVariant = Color(0xFFCBBCAA),
        outline = Color(0xFF54412D), error = Rose500,
    )
    AppPalette.SLATE -> darkColorScheme(
        primary = Color(0xFFD6455D), onPrimary = Color(0xFFFFF5F6),
        secondary = Color(0xFFD5B16A), onSecondary = Color(0xFF161E27), tertiary = Color(0xFFD5B16A),
        background = Color(0xFF0D1116), onBackground = Color(0xFFEEF2F6),
        surface = Color(0xFF161E27), onSurface = Color(0xFFEEF2F6),
        surfaceVariant = Color(0xFF1E2834), onSurfaceVariant = Color(0xFFB6C2CE),
        outline = Color(0xFF3C4D61), error = Rose500,
    )
}

private fun lightPaletteScheme(palette: AppPalette): ColorScheme = when (palette) {
    AppPalette.MAROON -> lightColorScheme(
        primary = MaroonLight, onPrimary = Color.White,
        secondary = GoldLight, onSecondary = Color.White, tertiary = GoldLight,
        background = Color(0xFFFBF7F2), onBackground = Color(0xFF231018),
        surface = Color.White, onSurface = Color(0xFF231018),
        surfaceVariant = Color(0xFFF4EAE4), onSurfaceVariant = Color(0xFF6B4D58),
        outline = Color(0xFFDFC7C1), error = Color(0xFFBA1E3F),
    )
    AppPalette.EMERALD -> lightColorScheme(
        primary = Color(0xFF0F6B4E), onPrimary = Color.White,
        secondary = Color(0xFF9A7228), onSecondary = Color.White, tertiary = Color(0xFF9A7228),
        background = Color(0xFFF3F7F5), onBackground = Color(0xFF11241D),
        surface = Color(0xFFFCFDFC), onSurface = Color(0xFF11241D),
        surfaceVariant = Color(0xFFEAF2EE), onSurfaceVariant = Color(0xFF3E5D51),
        outline = Color(0xFFB8CEC3), error = Color(0xFFBA1E3F),
    )
    AppPalette.SAPPHIRE -> lightColorScheme(
        primary = Color(0xFF1D4E89), onPrimary = Color.White,
        secondary = Color(0xFF9A7228), onSecondary = Color.White, tertiary = Color(0xFF9A7228),
        background = Color(0xFFF3F6FA), onBackground = Color(0xFF111D30),
        surface = Color(0xFFFCFDFE), onSurface = Color(0xFF111D30),
        surfaceVariant = Color(0xFFEAF0F8), onSurfaceVariant = Color(0xFF435673),
        outline = Color(0xFFB7C7DF), error = Color(0xFFBA1E3F),
    )
    AppPalette.PLUM -> lightColorScheme(
        primary = Color(0xFF5B2A75), onPrimary = Color.White,
        secondary = Color(0xFF9E7428), onSecondary = Color.White, tertiary = Color(0xFF9E7428),
        background = Color(0xFFF7F3F9), onBackground = Color(0xFF22132B),
        surface = Color(0xFFFDFCFE), onSurface = Color(0xFF22132B),
        surfaceVariant = Color(0xFFF1EAF5), onSurfaceVariant = Color(0xFF5B436A),
        outline = Color(0xFFC9B6D6), error = Color(0xFFBA1E3F),
    )
    AppPalette.AMBER -> lightColorScheme(
        primary = Color(0xFF9A5B13), onPrimary = Color.White,
        secondary = Color(0xFF8A6518), onSecondary = Color.White, tertiary = Color(0xFF8A6518),
        background = Color(0xFFF8F5EF), onBackground = Color(0xFF241A0F),
        surface = Color(0xFFFFFDF9), onSurface = Color(0xFF241A0F),
        surfaceVariant = Color(0xFFF4EDE2), onSurfaceVariant = Color(0xFF62513C),
        outline = Color(0xFFCEBFA6), error = Color(0xFFBA1E3F),
    )
    AppPalette.SLATE -> lightColorScheme(
        primary = Color(0xFFB82E49), onPrimary = Color.White,
        secondary = Color(0xFF8D6A2A), onSecondary = Color.White, tertiary = Color(0xFF8D6A2A),
        background = Color(0xFFF4F6F8), onBackground = Color(0xFF17212B),
        surface = Color.White, onSurface = Color(0xFF17212B),
        surfaceVariant = Color(0xFFECEFF3), onSurfaceVariant = Color(0xFF4B5A68),
        outline = Color(0xFFBCC6D1), error = Color(0xFFBA1E3F),
    )
}

@Composable
fun FinVaultTheme(
    darkTheme: Boolean = true,
    palette: AppPalette = AppPalette.MAROON,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) darkPaletteScheme(palette) else lightPaletteScheme(palette),
        content = content,
    )
}
