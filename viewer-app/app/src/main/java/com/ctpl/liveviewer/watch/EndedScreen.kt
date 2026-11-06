package com.ctpl.liveviewer.watch

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ctpl.liveviewer.ui.Backdrop

@Composable
fun EndedScreen(onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Backdrop).safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text("This live stream has ended", color = Color.White, fontSize = 20.sp)
        Text("Thanks for watching", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
        Button(
            onClick = onBack,
            modifier = Modifier.padding(top = 12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3A3F48), contentColor = Color.White),
        ) { Text("Back") }
    }
}
