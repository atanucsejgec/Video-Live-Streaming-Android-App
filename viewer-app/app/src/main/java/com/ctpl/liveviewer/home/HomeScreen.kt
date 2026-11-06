package com.ctpl.liveviewer.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.ui.LiveBadge
import com.ctpl.liveviewer.ui.ListBackground

@Composable
fun HomeScreen(viewModel: HomeViewModel, onOpen: (StreamSummary) -> Unit) {
    // Poll only while the list is on screen and the app is in front.
    LifecycleStartEffect(viewModel) {
        viewModel.start()
        onStopOrDispose { viewModel.stop() }
    }
    val state by viewModel.state.collectAsState()

    Box(Modifier.fillMaxSize().background(ListBackground).safeDrawingPadding()) {
        when (val s = state) {
            HomeState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            HomeState.Empty -> Message(
                "No live streams right now",
                "This screen will update when someone goes live",
            )
            HomeState.Unreachable -> Message("Can't reach the server. Trying again…", null)
            is HomeState.Streams -> StreamList(s.streams, s.offline, onOpen)
        }
    }
}

@Composable
private fun BoxScope.Message(title: String, hint: String?) {
    Column(
        Modifier.align(Alignment.Center).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 18.sp, textAlign = TextAlign.Center)
        if (hint != null) {
            Text(hint, fontSize = 14.sp, color = Color.Gray, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun StreamList(streams: List<StreamSummary>, offline: Boolean, onOpen: (StreamSummary) -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Live now", fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.padding(bottom = 4.dp))
        }
        if (offline) {
            item {
                Text("Can't reach the server. Trying again…", fontSize = 13.sp, color = Color.Gray)
            }
        }
        items(streams, key = { it.id }) { stream -> StreamCard(stream, onOpen) }
    }
}

@Composable
private fun StreamCard(stream: StreamSummary, onOpen: (StreamSummary) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable { onOpen(stream) },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(140.dp)
                .background(Brush.linearGradient(listOf(Color(0xFF59616E), Color(0xFF2F343C)))),
        ) {
            LiveBadge(Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                stream.title,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${stream.name} · 👁 ${stream.viewerCount}",
                fontSize = 13.sp,
                color = Color.Gray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
