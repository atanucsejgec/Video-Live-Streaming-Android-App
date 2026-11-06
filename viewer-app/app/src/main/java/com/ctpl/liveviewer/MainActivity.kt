package com.ctpl.liveviewer

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ctpl.liveviewer.api.StreamSummary
import com.ctpl.liveviewer.api.ViewerApi
import com.ctpl.liveviewer.data.Prefs
import com.ctpl.liveviewer.home.HomeScreen
import com.ctpl.liveviewer.home.HomeState
import com.ctpl.liveviewer.home.HomeViewModel
import com.ctpl.liveviewer.ui.ViewerTheme
import com.ctpl.liveviewer.watch.WatchScreen
import com.ctpl.liveviewer.watch.WatchViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api = ViewerApi(
        BuildConfig.API_BASE_URL,
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build(),
    )
    private lateinit var home: HomeViewModel
    private lateinit var viewerId: String

    private val localNetworkRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* refused: the list says it can't reach the server */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewerId = Prefs(this).viewerId()
        home = HomeViewModel(api, scope)
        // Debug builds talk to a server on the local network. Android 17 asks first.
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            localNetworkRequest.launch(LOCAL_NETWORK)
        }
        setContent { ViewerTheme { Root() } }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Which stream is open; null shows the list. Back from a stream returns here. */
    @Composable
    private fun Root() {
        var selected by remember { mutableStateOf<StreamSummary?>(null) }
        val autoOpen by home.autoOpen.collectAsState()
        val homeState by home.state.collectAsState()

        LaunchedEffect(autoOpen, homeState) {
            val id = autoOpen ?: return@LaunchedEffect
            val stream = (homeState as? HomeState.Streams)?.streams?.firstOrNull { it.id == id }
            if (stream != null) {
                if (selected == null) selected = stream
                home.autoOpenHandled()
            }
        }

        val current = selected
        if (current == null) {
            HomeScreen(home) { selected = it }
        } else {
            val watch = remember(current.id) { WatchViewModel(api, current.id, viewerId, current, scope) }
            WatchScreen(watch) { selected = null }
        }
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
