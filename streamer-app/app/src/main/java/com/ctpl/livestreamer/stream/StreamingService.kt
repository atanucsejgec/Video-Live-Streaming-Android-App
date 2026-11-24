package com.ctpl.livestreamer.stream

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.ctpl.livestreamer.BuildConfig
import com.ctpl.livestreamer.MainActivity
import com.ctpl.livestreamer.R
import com.ctpl.livestreamer.api.StreamOrientation
import com.ctpl.livestreamer.api.StreamerApi
import com.ctpl.livestreamer.session.SessionState
import com.ctpl.livestreamer.session.StreamSession
import com.pedro.library.view.OpenGlView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient

/**
 * Owns the broadcast so that it outlives the screen. Bound when the app opens, for the
 * preview. Started and foreground from Go Live until the session ends, so camera and
 * sound keep sending with the app in the background or swiped away. If Android kills
 * the process, the server sees the connection drop and treats it as connection lost.
 */
class StreamingService : Service() {
    companion object {
        /** Set on the activity intent when the notification's End Stream action is tapped. */
        const val EXTRA_CONFIRM_END = "confirm_end"

        private const val TAG = "StreamingService"
        private const val CHANNEL_ID = "live"
        private const val NOTIFICATION_ID = 1
        private const val REQUEST_OPEN_APP = 0
        private const val REQUEST_CONFIRM_END = 1
        private const val CONNECTING_TEXT = "Connecting…"

        /**
         * How long the service stays for the final end call and its retries. Longer than OkHttp's
         * default 10 s timeouts for connecting and reading, so a slow first try can still be
         * followed by another. Tries still running after this are cancelled with [scope].
         */
        private const val END_CALL_TIMEOUT_MS = 25_000L
    }

    inner class LocalBinder : Binder() {
        val service: StreamingService get() = this@StreamingService
    }

    private val binder = LocalBinder()

    /**
     * Lives as long as the service, not the screen. Main rather than Main.immediate, so
     * broadcaster callbacks queue behind the session's synchronous state changes.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val broadcaster by lazy(LazyThreadSafetyMode.NONE) { RootEncoderBroadcaster(this, scope) }

    val session: StreamSession by lazy(LazyThreadSafetyMode.NONE) {
        StreamSession(
            StreamerApi(BuildConfig.API_BASE_URL, OkHttpClient()),
            broadcaster,
            scope,
            System::currentTimeMillis,
        )
    }

    private val wakeLock by lazy(LazyThreadSafetyMode.NONE) {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "livestreamer:streaming")
            .apply { setReferenceCounted(false) }
    }

    /**
     * The shape the current or last stream was started in, so a reopened screen can lock to it.
     * Null until the first Go Live. Only meaningful while the session is running.
     */
    var streamOrientation: StreamOrientation? = null
        private set

    private var inForeground = false
    private var started = false
    private var shownText: String? = null
    private var stopJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        // Default importance so the shade shows it expanded, with End Stream in reach, but silent.
        val channel = NotificationChannel(CHANNEL_ID, "Live stream", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        scope.launch { session.state.collect(::onSessionState) }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** Not sticky: a restarted service has no stream to resume and may not open the camera. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        broadcaster.release()
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    fun attachPreview(view: OpenGlView) = broadcaster.attachPreview(view)

    fun detachPreview() = broadcaster.detachPreview()

    fun switchCamera() = broadcaster.switchCamera()

    /**
     * Call only while the UI is visible, because Android allows camera and microphone access
     * in the background only to a foreground service started from the foreground. [orientation]
     * must match the way the screen is held now. A start that Android refuses ends the session
     * with COULD_NOT_START.
     */
    fun goLive(name: String, title: String, orientation: StreamOrientation) {
        if (session.state.value != SessionState.Idle) return
        if (hasCapturePermissions() && enterForeground()) {
            streamOrientation = orientation
            session.goLive(name, title, orientation)
        } else {
            session.failToStart()
        }
    }

    private fun hasCapturePermissions() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * startForeground goes first. Once startForegroundService has succeeded Android kills the
     * app if startForeground then fails, and a refused start must not crash. Android accepts
     * startForeground on a bound service, and the later start keeps it alive after unbinding.
     */
    private fun enterForeground(): Boolean = try {
        val notification = buildNotification(CONNECTING_TEXT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        inForeground = true
        shownText = CONNECTING_TEXT
        startForegroundService(Intent(this, StreamingService::class.java))
        started = true
        true
    } catch (e: RuntimeException) {
        // SecurityException or ForegroundServiceStartNotAllowedException.
        Log.w(TAG, "Android refused the foreground service", e)
        leaveForeground()
        false
    }

    private fun onSessionState(state: SessionState) {
        when (state) {
            SessionState.Connecting -> keepRunning(CONNECTING_TEXT)
            is SessionState.Live -> keepRunning("Tap to return to your stream")
            is SessionState.Reconnecting -> keepRunning("Reconnecting…")
            is SessionState.Ended, SessionState.Idle -> finish()
        }
    }

    @SuppressLint("WakelockTimeout") // A stream has no known end; finish() releases it.
    private fun keepRunning(text: String) {
        wakeLock.acquire()
        if (inForeground && text != shownText) {
            shownText = text
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    /**
     * Leaves the foreground at once, but stops only after the final end call has had its chance,
     * because onDestroy cancels [scope]. With a screen still bound, Android keeps the service
     * until it unbinds, so that screen can still read the Ended state.
     */
    private fun finish() {
        releaseWakeLock()
        leaveForeground()
        if (!started) return
        stopJob?.cancel()
        stopJob = scope.launch {
            withTimeoutOrNull(END_CALL_TIMEOUT_MS) { session.awaitEndCall() }
            val current = session.state.value
            if (current is SessionState.Ended || current is SessionState.Idle) {
                started = false
                stopSelf()
            }
        }
    }

    private fun leaveForeground() {
        if (!inForeground) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
        shownText = null
    }

    private fun releaseWakeLock() {
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun buildNotification(text: String): Notification {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_live_notification)
            .setContentTitle("You are live")
            .setContentText(text)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setContentIntent(activityIntent(REQUEST_OPEN_APP, confirmEnd = false))
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_live_notification),
                    "End Stream",
                    activityIntent(REQUEST_CONFIRM_END, confirmEnd = true),
                ).build(),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    /** The request codes differ because PendingIntents that differ only in extras would merge. */
    private fun activityIntent(requestCode: Int, confirmEnd: Boolean): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (confirmEnd) intent.putExtra(EXTRA_CONFIRM_END, true)
        return PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
