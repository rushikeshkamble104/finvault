package com.finvault.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Emerald500 = Color(0xFF10B981)
val Emerald600 = Color(0xFF059669)
val Emerald400 = Color(0xFF34D399)
val Rose500 = Color(0xFFF43F5E)
val Amber500 = Color(0xFFF59E0B)
val Indigo500 = Color(0xFF6366F1)
val Sky500 = Color(0xFF0EA5E9)

private val FinVaultDark = darkColorScheme(
    primary = Emerald500,
    onPrimary = Color(0xFF022C22),
    secondary = Indigo500,
    tertiary = Amber500,
    background = Color(0xFF020617),      // slate-950
    onBackground = Color(0xFFF1F5F9),    // slate-100
    surface = Color(0xFF0F172A),         // slate-900
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E293B),  // slate-800
    onSurfaceVariant = Color(0xFF94A3B8),// slate-400
    outline = Color(0xFF334155),         // slate-700
    error = Rose500,
)

private val FinVaultLight = lightColorScheme(
    primary = Emerald600,
    onPrimary = Color.White,
    secondary = Indigo500,
    tertiary = Amber500,
    background = Color(0xFFF8FAFC),      // slate-50
    onBackground = Color(0xFF0F172A),    // slate-900
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),  // slate-100
    onSurfaceVariant = Color(0xFF64748B),// slate-500
    outline = Color(0xFFCBD5E1),         // slate-300
    error = Rose500,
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
