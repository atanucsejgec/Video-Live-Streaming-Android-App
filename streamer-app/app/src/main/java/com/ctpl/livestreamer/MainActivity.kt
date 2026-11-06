package com.ctpl.livestreamer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.content.ServiceConnection
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ctpl.livestreamer.api.StreamOrientation
import com.ctpl.livestreamer.data.Prefs
import com.ctpl.livestreamer.session.EndReason
import com.ctpl.livestreamer.session.SessionState
import com.ctpl.livestreamer.stream.StreamingService
import com.ctpl.livestreamer.ui.EndedDialog
import com.ctpl.livestreamer.ui.GetReadyScreen
import com.ctpl.livestreamer.ui.LiveScreen
import com.ctpl.livestreamer.ui.PermissionStatus
import com.ctpl.livestreamer.ui.StreamerTheme
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.view.OpenGlView
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private var service by mutableStateOf<StreamingService?>(null)
    private var confirmEnd by mutableStateOf(false)

    /** Bumped when permissions may have changed, so the screens read them again. */
    private var permissionTick by mutableIntStateOf(0)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as StreamingService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readIntent(intent)
        // Bound for the whole life of the activity and, with configChanges, across rotation.
        // An unbind and rebind would let the service stop and lose an Ended state unread.
        bindService(Intent(this, StreamingService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { StreamerTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(StreamingService.EXTRA_CONFIRM_END, false) == true) {
            intent.removeExtra(StreamingService.EXTRA_CONFIRM_END)
            confirmEnd = true
        }
    }

    override fun onResume() {
        super.onResume()
        permissionTick++
    }

    override fun onDestroy() {
        service?.detachPreview()
        unbindService(connection)
        service = null
        super.onDestroy()
    }

    private fun granted(permission: String) =
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun requestedPermissions(): Array<String> = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        // Debug builds talk to a server on the local network. Android 17 asks first.
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT >= 37) add(LOCAL_NETWORK)
    }.toTypedArray()

    private fun permissionStatus() = PermissionStatus(
        cameraAndMic = granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO),
        notifications = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS),
    )

    private fun currentOrientation() =
        if (CameraHelper.isPortrait(this)) StreamOrientation.PORTRAIT else StreamOrientation.LANDSCAPE

    private fun lockOrientation(streamOrientation: StreamOrientation?) {
        requestedOrientation = when {
            streamOrientation == null -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            // Already the right shape: keep exactly this rotation, even reverse landscape.
            streamOrientation == currentOrientation() -> ActivityInfo.SCREEN_ORIENTATION_LOCKED
            streamOrientation == StreamOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    private fun batteryNoteNeeded() =
        !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openAppSettings() = startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    )

    private fun openBatterySettings() =
        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    @Composable
    private fun Root() {
        val svc = service
        val prefs = remember { Prefs(this) }
        val state by remember(svc) { svc?.session?.state ?: MutableStateFlow<SessionState>(SessionState.Idle) }
            .collectAsState()
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionTick++
        }
        LaunchedEffect(Unit) {
            val missing = requestedPermissions().filterNot(::granted)
            if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray())
        }

        val running = state is SessionState.Connecting || state is SessionState.Live || state is SessionState.Reconnecting
        // Keep the screen on and the shape fixed for as long as the stream runs.
        DisposableEffect(running) {
            if (running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        LaunchedEffect(running, svc) {
            if (running) lockOrientation(svc?.streamOrientation) else lockOrientation(null)
        }
        // A stale End Stream tap must not linger and pop up at the next stream.
        LaunchedEffect(state, svc) {
            if (svc != null && !running) confirmEnd = false
            if ((state as? SessionState.Ended)?.reason == EndReason.BY_USER) svc?.session?.reset()
        }

        @Suppress("UNUSED_VARIABLE") val tick = permissionTick
        val permissions = permissionStatus()

        Box(Modifier.fillMaxSize()) {
            if (permissions.cameraAndMic && state !is SessionState.Ended) CameraPreview(svc)
            when (val s = state) {
                SessionState.Idle, SessionState.Connecting, is SessionState.Ended -> GetReadyScreen(
                    initialName = prefs.name,
                    permissions = permissions,
                    connecting = s == SessionState.Connecting,
                    showBatteryNote = batteryNoteNeeded(),
                    onFlip = { svc?.switchCamera() },
                    onGoLive = { name, title ->
                        prefs.name = name
                        svc?.goLive(name, title, currentOrientation())
                    },
                    onOpenSettings = ::openAppSettings,
                    onOpenBatterySettings = ::openBatterySettings,
                )
                is SessionState.Live -> LiveContent(svc, s.startedAtMillis, s.viewerCount, s.muted, false)
                is SessionState.Reconnecting -> LiveContent(svc, s.startedAtMillis, s.viewerCount, s.muted, true)
            }
            (state as? SessionState.Ended)?.takeIf { it.reason != EndReason.BY_USER }?.let {
                EndedDialog(it.reason) { svc?.session?.reset() }
            }
        }
    }

    @Composable
    private fun LiveContent(svc: StreamingService?, startedAt: Long, viewers: Int, muted: Boolean, reconnecting: Boolean) {
        LiveScreen(
            startedAtMillis = startedAt,
            viewerCount = viewers,
            muted = muted,
            reconnecting = reconnecting,
            confirmingEnd = confirmEnd,
            onFlip = { svc?.switchCamera() },
            onToggleMute = { svc?.session?.toggleMute() },
            onRequestEnd = { confirmEnd = true },
            onConfirmEnd = {
                confirmEnd = false
                svc?.session?.endStream()
            },
            onCancelEnd = { confirmEnd = false },
        )
    }

    /** Hands the preview surface to the service, and takes it back when this goes away. */
    @Composable
    private fun CameraPreview(svc: StreamingService?) {
        var view by remember { mutableStateOf<OpenGlView?>(null) }
        AndroidView(factory = { ctx -> OpenGlView(ctx).also { view = it } }, modifier = Modifier.fillMaxSize())
        DisposableEffect(svc, view) {
            val v = view
            if (svc != null && v != null) svc.attachPreview(v)
            onDispose { svc?.detachPreview() }
        }
    }

    private companion object {
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
