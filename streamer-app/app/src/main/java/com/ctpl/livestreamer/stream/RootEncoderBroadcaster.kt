package com.ctpl.livestreamer.stream

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.ctpl.livestreamer.api.StreamOrientation
import com.pedro.common.ConnectChecker
import com.pedro.common.onMainThreadHandler
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.input.video.CameraCallbacks
import com.pedro.encoder.input.video.CameraHelper
import com.pedro.library.generic.GenericStream
import com.pedro.library.util.BitrateAdapter
import kotlinx.coroutines.CoroutineScope

/**
 * [Broadcaster] on RootEncoder's GenericStream: Camera2 and microphone over RTMP.
 * Call everything on the main thread, where RootEncoder also delivers its callbacks.
 * Camera and encoders are tied to the stream and the preview surface, not to any
 * screen: they keep running while streaming with no preview attached.
 */
class RootEncoderBroadcaster(
    private val context: Context,
    scope: CoroutineScope,
) : Broadcaster {
    private companion object {
        const val TAG = "RootEncoderBroadcaster"
        const val ROTATION_LANDSCAPE = 0
        const val ROTATION_PORTRAIT = 90

        /** Longer than RtmpClient needs to report failure: its socket timeout is 5 s per step. */
        const val ATTEMPT_TIMEOUT_MS = 15_000L

        /** Only draws when the camera has sent no frame for a tick, as ScreenService does. */
        const val FROZEN_FRAME_FPS = 15
    }

    override var listener: BroadcastListener? = null

    private var previewHolder: SurfaceHolder? = null
    private var videoPrepared = false
    private var attemptStartedAt: Long? = null
    private var hasConnected = false

    private val connectChecker: ConnectChecker = object : ConnectChecker {
        override fun onConnectionStarted(url: String) {
            bitrateAdapter.reset()
        }

        override fun onConnectionSuccess() {
            attemptStartedAt = null
            hasConnected = true
            listener?.onConnected()
        }

        override fun onConnectionFailed(reason: String) {
            Log.w(TAG, "Connection failed: $reason")
            attemptStartedAt = null
            listener?.onDisconnected()
        }

        /**
         * RtmpClient fires this only from our own stopStream, never for a lost connection
         * (those arrive as onConnectionFailed), so it says nothing the session needs.
         */
        override fun onDisconnect() {}

        override fun onAuthError() {
            Log.w(TAG, "Server refused the stream")
            attemptStartedAt = null
            listener?.onDisconnected()
        }

        override fun onAuthSuccess() {}

        override fun onNewBitrate(bitrate: Long) {
            bitrateAdapter.adaptBitrate(bitrate, stream.getStreamClient().hasCongestion())
        }
    }

    private val stream: GenericStream = GenericStream(context, connectChecker).apply {
        // Follow the screen on the Get Ready preview; start() turns this off to lock the video.
        getGlInterface().autoHandleOrientation = true
        // StreamSession decides when to give up. RtmpClient.reConnect uses up this budget and
        // only a full disconnect restores it, so a smaller number would run out on a long stream.
        getStreamClient().setReTries(Int.MAX_VALUE)
        // With the camera gone, frozen frames keep video keyframes coming. The server cuts its HLS
        // segments on those, so without them viewers would lose the sound too. Set before the GL
        // thread starts, because ForceRenderer reads it only then.
        getGlInterface().setForceRender(true, FROZEN_FRAME_FPS)
    }

    private val cameraRecovery: CameraRecovery = CameraRecovery(
        scope,
        reopen = ::reopenCamera,
        onGaveUp = { listener?.onCameraLost() },
    )

    /** Camera2ApiManager calls these on its own thread or inside the call that opens the camera. */
    private val cameraCallbacks = object : CameraCallbacks {
        override fun onCameraChanged(facing: CameraHelper.Facing) {}

        override fun onCameraOpened() = onMainThreadHandler { cameraRecovery.recovered() }

        override fun onCameraError(error: String) = onMainThreadHandler { onCameraFailed(error) }

        override fun onCameraDisconnected() = onMainThreadHandler { onCameraFailed("Camera disconnected") }
    }

    init {
        camera?.setCameraCallback(cameraCallbacks)
    }

    private val bitrateAdapter: BitrateAdapter = BitrateAdapter { total ->
        stream.setVideoBitrateOnFly(VideoConfig.videoBitrateFor(total))
    }

    private val previewCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = startPreview(holder)

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            stream.getGlInterface().setPreviewResolution(width, height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) = stopPreview()
    }

    /**
     * Throws if capture can't be set up or the camera can't be asked to open. The camera's answer
     * can arrive after this returns, so a failed open is reported through
     * [BroadcastListener.onCameraLost] instead.
     */
    override fun start(rtmpUrl: String, orientation: StreamOrientation) {
        try {
            startCapture(rtmpUrl, orientation)
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the stream", e)
            throw e
        }
    }

    /**
     * Preparing again on every start also restores the full bitrate, because the encoder
     * otherwise keeps the last lowered value between streams. prepareVideo rejects a running
     * preview, so a visible preview restarts here.
     */
    private fun startCapture(rtmpUrl: String, orientation: StreamOrientation) {
        hasConnected = false
        cameraRecovery.cancel()
        stopPreview()
        stream.getGlInterface().autoHandleOrientation = false
        prepareVideo(
            when (orientation) {
                StreamOrientation.PORTRAIT -> ROTATION_PORTRAIT
                StreamOrientation.LANDSCAPE -> ROTATION_LANDSCAPE
            },
        )
        check(
            stream.prepareAudio(
                VideoConfig.AUDIO_SAMPLE_RATE,
                VideoConfig.AUDIO_STEREO,
                VideoConfig.AUDIO_BITRATE,
            ),
        ) { "Could not prepare audio" }
        (stream.audioSource as? MicrophoneSource)?.unMute()
        bitrateAdapter.setMaxBitrate(VideoConfig.VIDEO_BITRATE + VideoConfig.AUDIO_BITRATE)
        restartPreview()
        attemptStartedAt = SystemClock.elapsedRealtime()
        stream.startStream(rtmpUrl)
        check(stream.videoSource.isRunning()) { "Could not open the camera" }
    }

    /**
     * Keeps camera and encoders running. Skips the call while an attempt is in flight, because
     * RtmpClient.reConnect would cancel it and a slow network would then never finish connecting.
     */
    override fun retry(rtmpUrl: String) {
        if (!stream.isStreaming) return
        val now = SystemClock.elapsedRealtime()
        val startedAt = attemptStartedAt
        if (startedAt != null && now - startedAt < ATTEMPT_TIMEOUT_MS) return
        attemptStartedAt = now
        stream.getStreamClient().reTry(0, "Session retry", rtmpUrl)
    }

    override fun stop() {
        attemptStartedAt = null
        hasConnected = false
        cameraRecovery.cancel()
        try {
            if (stream.isStreaming && !stream.stopStream()) videoPrepared = false
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not stop the stream cleanly", e)
            videoPrepared = false
        }
        stream.getGlInterface().autoHandleOrientation = true
        restartPreview()
    }

    override fun setMuted(muted: Boolean) {
        val microphone = stream.audioSource as? MicrophoneSource ?: return
        if (muted) microphone.mute() else microphone.unMute()
    }

    override fun switchCamera() {
        try {
            camera?.switchCamera()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not switch camera", e)
        }
    }

    fun attachPreview(view: SurfaceView) {
        detachPreview()
        previewHolder = view.holder.also { it.addCallback(previewCallback) }
        restartPreview()
    }

    /** Releases the camera unless streaming, which keeps capture running. */
    fun detachPreview() {
        previewHolder?.removeCallback(previewCallback)
        previewHolder = null
        stopPreview()
    }

    fun release() {
        previewHolder?.removeCallback(previewCallback)
        previewHolder = null
        listener = null
        cameraRecovery.cancel()
        camera?.setCameraCallback(null)
        try {
            stream.release()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not release the stream cleanly", e)
        }
    }

    private val camera: Camera2Source?
        get() = stream.videoSource as? Camera2Source

    /** Before the first connection this is a failed start. After it, sound keeps going while we retry. */
    private fun onCameraFailed(reason: String) {
        Log.w(TAG, "Camera failed: $reason")
        if (!stream.isStreaming) return
        if (hasConnected) cameraRecovery.lost() else listener?.onCameraLost()
    }

    /**
     * Closes and opens the camera the way Camera2Source.switchCamera does. Not Camera2Source.restart:
     * after a failed open it sees isRunning with no device, does nothing and still returns true.
     */
    private fun reopenCamera() {
        val source = camera ?: return
        val texture = source.surfaceTexture ?: return
        try {
            source.stop()
            source.start(texture)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not reopen the camera", e)
        }
    }

    /**
     * RootEncoder takes the camera's landscape size for both shapes and swaps it for rotation
     * 90, so portrait really encodes 720x1280. It also reads the display rotation here, which
     * keeps the picture upright when the phone is held in reverse landscape.
     */
    private fun prepareVideo(rotation: Int) {
        videoPrepared = false
        check(
            stream.prepareVideo(
                width = VideoConfig.WIDTH,
                height = VideoConfig.HEIGHT,
                bitrate = VideoConfig.VIDEO_BITRATE,
                fps = VideoConfig.FPS,
                iFrameInterval = VideoConfig.KEYFRAME_SECONDS,
                rotation = rotation,
            ),
        ) { "Could not prepare video" }
        videoPrepared = true
    }

    private fun restartPreview() {
        val holder = previewHolder ?: return
        if (holder.surface.isValid) startPreview(holder)
    }

    private fun startPreview(holder: SurfaceHolder) {
        if (stream.isOnPreview) return
        try {
            if (!videoPrepared) {
                prepareVideo(if (CameraHelper.isPortrait(context)) ROTATION_PORTRAIT else ROTATION_LANDSCAPE)
            }
            val frame = holder.surfaceFrame
            stream.startPreview(holder.surface, frame.width(), frame.height())
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not start the preview", e)
            stopPreview()
        }
    }

    private fun stopPreview() {
        if (stream.isOnPreview) stream.stopPreview()
    }
}
