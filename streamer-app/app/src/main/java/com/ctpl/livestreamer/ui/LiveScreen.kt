package com.ctpl.livestreamer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

fun formatElapsed(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@Composable
fun ControlPill(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .background(Scrim, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.White, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun LiveScreen(
    startedAtMillis: Long,
    viewerCount: Int,
    muted: Boolean,
    reconnecting: Boolean,
    confirmingEnd: Boolean,
    onFlip: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestEnd: () -> Unit,
    onConfirmEnd: () -> Unit,
    onCancelEnd: () -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (reconnecting) {
            Column(
                Modifier.fillMaxSize().background(Color(0x88000000)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("Reconnecting…", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Check your internet connection", color = Color(0xDDFFFFFF))
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row(
                Modifier.fillMaxWidth().align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "LIVE  ${formatElapsed(now - startedAtMillis)}",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.background(LiveRed, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                )
                Text(
                    "👁 $viewerCount",
                    color = Color.White,
                    modifier = Modifier.background(Scrim, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            Column(
                Modifier.align(Alignment.BottomCenter).widthIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ControlPill("Flip", onFlip, Modifier.weight(1f))
                    ControlPill(if (muted) "Unmute" else "Mute", onToggleMute, Modifier.weight(1f))
                }
                Button(
                    onClick = onRequestEnd,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = LiveRed, contentColor = Color.White),
                ) { Text("End Stream") }
            }
        }
    }

    if (confirmingEnd) {
        AlertDialog(
            onDismissRequest = onCancelEnd,
            title = { Text("End the stream?") },
            text = { Text("Viewers will see that the stream has ended.") },
            confirmButton = { TextButton(onClick = onConfirmEnd) { Text("End Stream", color = LiveRed) } },
            dismissButton = { TextButton(onClick = onCancelEnd) { Text("Keep streaming") } },
        )
    }
}
