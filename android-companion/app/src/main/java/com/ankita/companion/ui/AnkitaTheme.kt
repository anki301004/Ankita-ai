package com.ankita.companion.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Shared AMOLED visual tokens for the unified ANKITA AI Android application.
 * Matches existing Companion and Voice styling without adding external dependencies.
 */
object AnkitaColors {
    val Background = Color(0xFF05070D)
    val Card = Color(0xFF0B101B)
    val SurfaceSubtle = Color(0xFF121A2B)
    val BorderHairline = Color(0xFF1E2940)
    val Teal = Color(0xFF0F5C6E)
    val TealDeep = Color(0xFF071921)
    val Cyan = Color(0xFF22D3EE)
    val CyanGlow = Color(0xFF67E8F9)
    val Purple = Color(0xFFA855F7)
    val Green = Color(0xFF10B981)
    val Amber = Color(0xFFF59E0B)
    val Red = Color(0xFFEF4444)
    val DangerText = Color(0xFFF87171)
    val TextPrimary = Color(0xFFEDF2FA)
    val TextSecondary = Color(0xFF94A3B8)
}

object AnkitaSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
    val cardRadius = 16.dp
    val buttonRadius = 12.dp
    val inputRadius = 10.dp
    val tabletBreakpoint = 720.dp
}

object AnkitaTypography {
    val BrandTitle = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = AnkitaColors.TextPrimary
    )
    val PageSubtitle = TextStyle(
        fontSize = 12.sp,
        color = AnkitaColors.TextSecondary
    )
    val CardTitle = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = AnkitaColors.TextPrimary
    )
    val Body = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = AnkitaColors.TextPrimary
    )
    val Caption = TextStyle(
        fontSize = 11.sp,
        lineHeight = 16.sp,
        color = AnkitaColors.TextSecondary
    )
    val Mono = TextStyle(
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
        color = AnkitaColors.TextSecondary
    )
}

val AnkitaDarkColorScheme = darkColorScheme(
    primary = AnkitaColors.Cyan,
    onPrimary = AnkitaColors.Background,
    secondary = AnkitaColors.Purple,
    onSecondary = AnkitaColors.TextPrimary,
    background = AnkitaColors.Background,
    onBackground = AnkitaColors.TextPrimary,
    surface = AnkitaColors.Card,
    onSurface = AnkitaColors.TextPrimary,
    surfaceVariant = AnkitaColors.SurfaceSubtle,
    onSurfaceVariant = AnkitaColors.TextSecondary,
    error = AnkitaColors.Red,
    onError = AnkitaColors.TextPrimary,
    outline = AnkitaColors.BorderHairline
)

@Composable
fun AnkitaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AnkitaDarkColorScheme,
        content = content
    )
}
