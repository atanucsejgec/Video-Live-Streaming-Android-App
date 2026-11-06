package com.ctpl.liveviewer.watch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** [selected] is the chosen option's trackIndex, null for Auto. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualitySheet(
    options: List<QualityOption>,
    selected: Int?,
    onChoose: (QualityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Quality", fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            options.forEach { option ->
                val current = option.trackIndex == selected
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onChoose(option) }
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                ) {
                    Text(
                        if (current) "✓  ${option.label}" else "     ${option.label}",
                        fontSize = 16.sp,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
