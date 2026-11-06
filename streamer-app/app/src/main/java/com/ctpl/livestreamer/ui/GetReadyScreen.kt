package com.ctpl.livestreamer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** What the streamer still needs to allow before Go Live can work. */
data class PermissionStatus(
    val cameraAndMic: Boolean,
    val notifications: Boolean,
)

@Composable
fun GetReadyScreen(
    initialName: String,
    permissions: PermissionStatus,
    connecting: Boolean,
    showBatteryNote: Boolean,
    onFlip: () -> Unit,
    onGoLive: (name: String, title: String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var title by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<GoLiveError?>(null) }

    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp)) {
        if (permissions.cameraAndMic) {
            ControlPill("Flip", onFlip, Modifier.align(Alignment.TopEnd))
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!permissions.cameraAndMic) {
                Note(
                    "Camera and microphone access is needed to stream. Allow both in Settings.",
                    "Open Settings",
                    onOpenSettings,
                )
            } else if (!permissions.notifications) {
                Note("Notifications are off, so the \"You are live\" notification will not show. You can still go live.")
            }
            if (showBatteryNote) {
                Note(
                    "To keep streaming when you leave the app, allow this app to run in the background",
                    "Battery settings",
                    onOpenBatterySettings,
                )
            }
            Field("Your name", name, error in nameErrors, error) { name = it; error = null }
            Field("Stream title", title, error in titleErrors, error) { title = it; error = null }
            Button(
                onClick = {
                    val problem = validateGoLive(name, title)
                    error = problem
                    if (problem == null) onGoLive(name.trim(), title.trim())
                },
                enabled = !connecting && permissions.cameraAndMic,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = LiveRed, contentColor = Color.White),
            ) { Text(if (connecting) "Connecting…" else "Go Live") }
        }
    }
}

private val nameErrors = setOf(GoLiveError.NAME_MISSING, GoLiveError.NAME_TOO_LONG)
private val titleErrors = setOf(GoLiveError.TITLE_MISSING, GoLiveError.TITLE_TOO_LONG)

@Composable
private fun Field(label: String, value: String, isError: Boolean, error: GoLiveError?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = isError,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Scrim,
            unfocusedContainerColor = Scrim,
            errorContainerColor = Scrim,
        ),
        supportingText = if (isError && error != null) ({ Text(error.message()) }) else null,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Note(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Scrim, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, color = Color.White, style = androidx.compose.material3.MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}
