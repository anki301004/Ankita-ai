package com.ankita.companion.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ankita.companion.R

/**
 * Lightweight visual state for the reusable native ANKITA AI brand orb.
 */
enum class AnkitaOrbState {
    IDLE,
    ACTIVE,
    PAUSED,
    STOPPED
}

/**
 * Reusable native Jetpack Compose emblem rendering the original ANKITA AI glass mark
 * (from public/pwa-512x512.png) inside a cyan/teal/purple optical rim.
 *
 * Uses zero extra dependencies and avoids background animation loops when idle.
 */
@Composable
fun AnkitaOrb(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    state: AnkitaOrbState = AnkitaOrbState.IDLE,
    contentDescription: String? = "ANKITA AI"
) {
    val rimBrush = when (state) {
        AnkitaOrbState.STOPPED -> Brush.sweepGradient(
            listOf(
                AnkitaColors.Red,
                AnkitaColors.DangerText,
                AnkitaColors.Red.copy(alpha = 0.55f),
                AnkitaColors.Red
            )
        )
        AnkitaOrbState.PAUSED -> Brush.sweepGradient(
            listOf(
                AnkitaColors.Amber,
                AnkitaColors.Amber.copy(alpha = 0.5f),
                AnkitaColors.Teal,
                AnkitaColors.Amber
            )
        )
        AnkitaOrbState.ACTIVE -> Brush.sweepGradient(
            listOf(
                AnkitaColors.CyanGlow,
                AnkitaColors.Cyan,
                AnkitaColors.Purple,
                AnkitaColors.CyanGlow
            )
        )
        AnkitaOrbState.IDLE -> Brush.sweepGradient(
            listOf(
                AnkitaColors.CyanGlow.copy(alpha = 0.85f),
                AnkitaColors.Cyan.copy(alpha = 0.55f),
                AnkitaColors.Purple.copy(alpha = 0.50f),
                AnkitaColors.Teal.copy(alpha = 0.70f),
                AnkitaColors.CyanGlow.copy(alpha = 0.85f)
            )
        )
    }

    val haloColor: Color = when (state) {
        AnkitaOrbState.STOPPED -> AnkitaColors.Red.copy(alpha = 0.28f)
        AnkitaOrbState.PAUSED -> AnkitaColors.Amber.copy(alpha = 0.22f)
        AnkitaOrbState.ACTIVE -> AnkitaColors.Cyan.copy(alpha = 0.34f)
        AnkitaOrbState.IDLE -> AnkitaColors.Teal.copy(alpha = 0.32f)
    }

    val rimWidth = if (size >= 40.dp) 2.dp else 1.5.dp
    val innerPad = if (size >= 40.dp) 2.5.dp else 2.dp

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(haloColor, AnkitaColors.TealDeep)
                )
            )
            .border(width = rimWidth, brush = rimBrush, shape = CircleShape)
            .padding(innerPad),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.ankita_logo_mark),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
        )
    }
}
