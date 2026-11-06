package com.ctpl.livestreamer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val LiveRed = Color(0xFFE0262F)
val Scrim = Color(0x99000000)
val Backdrop = Color(0xFF15171B)

private val colors = darkColorScheme(
    primary = LiveRed,
    onPrimary = Color.White,
    background = Backdrop,
    surface = Backdrop,
)

@Composable
fun StreamerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
