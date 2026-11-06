package com.ctpl.livestreamer.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.ctpl.livestreamer.session.EndReason

fun endedMessage(reason: EndReason): String = when (reason) {
    EndReason.BY_USER -> "The stream has ended"
    EndReason.CONNECTION_LOST -> "The connection was lost, so the stream ended"
    EndReason.COULD_NOT_START -> "Could not start the stream. Check your internet connection and try again"
    EndReason.CAMERA_LOST -> "The camera stopped working, so the stream ended"
}

@Composable
fun EndedDialog(reason: EndReason, onBack: () -> Unit) {
    AlertDialog(
        onDismissRequest = onBack,
        title = { Text("Stream ended") },
        text = { Text(endedMessage(reason)) },
        confirmButton = { TextButton(onClick = onBack) { Text("Back to Get Ready") } },
    )
}
