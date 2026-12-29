package com.cross.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.Display
import android.view.WindowManager
import android.widget.Toast
import com.cross.sync.syncing.network.AvcAnnexB
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.network.ClipboardClient
import com.cross.sync.syncing.network.ScreenInput
import com.cross.sync.syncing.network.ScreenStreamFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import kotlin.math.max
import kotlin.math.roundToInt

/** Owns exactly one user-authorized projection and releases it on every exit. */
class ScreenCaptureService : Service() {
    private val client: ClipboardClient by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val frames = Channel<ScreenStreamFrame>(3)
    private var needsKeyFrame = true
    private var lastKeyFrameRequestAt: Long? = null
    private var lastBitRateReductionAt: Long? = null
    private var stableFrames = 0
    private var bitRate = 3_000_000
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: MediaCodec? = null
    private var surface: Surface? = null
    private var codecConfig = ByteArray(0)
    private var width = 0
    private var height = 0
    private var stopping = false
    private var allowControl = false
    private var capturedSize: Pair<Int, Int>? = null
    private var viewport: Viewport? = null
    private var viewportCounter = 0

    private data class Viewport(val id: Int, val width: Int, val height: Int, val rotation: Int)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = finishCapture()
        override fun onCapturedContentResize(width: Int, height: Int) {
            if (Build.VERSION.SDK_INT >= 34) {
                if (capturedSize != (width to height)) viewport = null
                capturedSize = width to height
                resize(width, height)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            finishCapture()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        val data = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(RESULT_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") intent?.getParcelableExtra(RESULT_DATA)
        val result = intent?.getIntExtra(RESULT_CODE, 0) ?: 0
        val requestToken = intent?.getStringExtra(REQUEST_TOKEN)
        allowControl = !requestToken.isNullOrEmpty() &&
            intent?.getBooleanExtra(ALLOW_CONTROL, false) == true && ScreenControlService.isAvailable.value
        if (data == null || result != android.app.Activity.RESULT_OK) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION_ID, notification())
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val capture = requireNotNull(manager.getMediaProjection(result, data))
            projection = capture
            capture.registerCallback(projectionCallback, handler)
            val metrics = resources.displayMetrics
            val (displayWidth, displayHeight) = displaySize()
            if (Build.VERSION.SDK_INT < 34) capturedSize = displayWidth to displayHeight
            configureEncoder(displayWidth, displayHeight)
            display = capture.createVirtualDisplay(
                "CrossSync screen", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler,
            )
            if (allowControl) {
                scope.launch {
                    client.observeConnectedState().first { it !is ClientConnectState.Connected }
                    finishCapture()
                }
            }
            scope.launch(Dispatchers.IO) {
                try {
                    client.streamScreen(frames.receiveAsFlow(), requestToken, onKeyFrameRequested = {
                        withContext(Dispatchers.Main.immediate) { encoder?.let(::requestKeyFrame) }
                    }) { input ->
                        withContext(Dispatchers.Main.immediate) { performInput(input) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "Screen connection failed", error)
                    handler.post { failCapture("Can't share the screen. Check the connection to your Mac and retry.") }
                } finally {
                    handler.post { finishCapture() }
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Screen capture did not start", error)
            failCapture("Can't start screen capture on this device.")
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (Build.VERSION.SDK_INT < 34) {
            val (displayWidth, displayHeight) = displaySize()
            if (capturedSize != (displayWidth to displayHeight)) viewport = null
            capturedSize = displayWidth to displayHeight
            resize(displayWidth, displayHeight)
        }
    }

    private fun resize(captureWidth: Int, captureHeight: Int) {
        if (display == null || stopping || captureWidth <= 0 || captureHeight <= 0) return
        val (newWidth, newHeight) = scaledSize(captureWidth, captureHeight)
        if (width == newWidth && height == newHeight) return
        try {
            display?.surface = null
            releaseEncoder()
            configureEncoder(captureWidth, captureHeight)
            display?.resize(width, height, resources.displayMetrics.densityDpi)
            display?.surface = surface
        } catch (_: Exception) {
            failCapture("Can't resize the shared screen. Start a new session to retry.")
        }
    }

    private fun configureEncoder(captureWidth: Int, captureHeight: Int) {
        val size = scaledSize(captureWidth, captureHeight)
        width = size.first
        height = size.second
        codecConfig = ByteArray(0)
        needsKeyFrame = true
        lastKeyFrameRequestAt = null
        lastBitRateReductionAt = null
        stableFrames = 0
        bitRate = 3_000_000
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 350_000)
            if (Build.VERSION.SDK_INT >= 29) setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f)
        }
        val codecName = checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)) {
            "No compatible H.264 surface encoder"
        }
        val codec = MediaCodec.createByCodecName(codecName)
        encoder = codec
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                if (encoder !== codec) return
                val parts = listOf("csd-0", "csd-1").mapNotNull { name ->
                    format.getByteBuffer(name)?.duplicate()?.let { buffer ->
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                    }
                }
                if (parts.isNotEmpty()) {
                    try {
                        codecConfig = parts.fold(ByteArray(0)) { all, part -> all + AvcAnnexB.normalize(part, configuration = true) }
                    } catch (_: IllegalArgumentException) {
                        showFormatError()
                    }
                }
            }
            override fun onError(codec: MediaCodec, error: MediaCodec.CodecException) {
                if (encoder === codec) {
                    Log.w(TAG, "Screen encoder failed", error)
                    failCapture("Screen capture stopped because the video encoder failed.")
                }
            }
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (encoder !== codec) return
                try {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { buffer.get(it) }
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            val normalized = AvcAnnexB.normalize(bytes, configuration = true)
                            if (normalized.size >= codecConfig.size) codecConfig = normalized
                        } else {
                            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                            val normalized = AvcAnnexB.normalize(bytes)
                            if (!needsKeyFrame || key) {
                                val frame = ScreenStreamFrame(
                                    if (key) codecConfig + normalized else normalized,
                                    viewportForFrame(key),
                                )
                                val sent = frame.bytes.size <= 2_000_000 && frames.trySend(frame).isSuccess
                                if (sent) {
                                    needsKeyFrame = false
                                    stableFrames++
                                    if (stableFrames >= 120 && bitRate < 3_000_000) {
                                        updateBitRate(codec, minOf(3_000_000, bitRate + 250_000))
                                        stableFrames = 0
                                    }
                                } else {
                                    needsKeyFrame = true
                                    requestKeyFrame(codec)
                                    stableFrames = 0
                                    val now = SystemClock.elapsedRealtime()
                                    if (bitRate > 750_000 && lastBitRateReductionAt?.let { now - it >= 1_000 } != false) {
                                        updateBitRate(codec, maxOf(750_000, bitRate * 3 / 4))
                                        lastBitRateReductionAt = now
                                    }
                                }
                            }
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                } catch (_: IllegalArgumentException) {
                    showFormatError()
                } catch (_: Exception) {
                    finishCapture()
                }
            }
        }, handler)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
    }

    private fun showFormatError() {
        failCapture("Unsupported H.264 encoder output")
    }

    private fun failCapture(message: String) {
        if (stopping) return
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finishCapture()
    }

    private fun updateBitRate(codec: MediaCodec, value: Int) {
        runCatching {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, value) })
            bitRate = value
        }
    }

    private fun requestKeyFrame(codec: MediaCodec) {
        val now = SystemClock.elapsedRealtime()
        if (stopping || lastKeyFrameRequestAt?.let { now - it < 250 } == true) return
        needsKeyFrame = true
        lastKeyFrameRequestAt = now
        runCatching {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    @Suppress("DEPRECATION")
    private fun displaySize(): Pair<Int, Int> {
        val windowManager = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val size = Point()
            windowManager.defaultDisplay.getRealSize(size)
            size.x to size.y
        }
    }

    private fun defaultDisplayRotation(): Int? =
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation

    private fun controlAvailable(): Boolean = allowControl && !stopping && display != null &&
        client.observeConnectedState().value is ClientConnectState.Connected &&
        ScreenControlService.isAvailable.value &&
        getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun viewportForFrame(key: Boolean): Int? {
        if (!controlAvailable()) {
            viewport = null
            return null
        }
        val size = displaySize()
        val rotation = defaultDisplayRotation()
        if (rotation == null || size != capturedSize) {
            viewport = null
            return null
        }
        val (displayWidth, displayHeight) = size
        val current = viewport
        if (current?.width == displayWidth && current.height == displayHeight && current.rotation == rotation) {
            return current.id
        }
        viewport = if (key) Viewport(++viewportCounter, displayWidth, displayHeight, rotation) else null
        return viewport?.id
    }

    private fun performInput(input: ScreenInput) {
        val current = viewport ?: return
        if (!controlAvailable() || input.viewport != current.id ||
            defaultDisplayRotation() != current.rotation ||
            displaySize() != (current.width to current.height)
        ) return
        ScreenControlService.perform(input, current.width, current.height)
    }

    private fun scaledSize(w: Int, h: Int): Pair<Int, Int> {
        val scale = minOf(1.0, 1280.0 / max(w, h))
        fun even(value: Int) = max(2, (value * scale).roundToInt() / 2 * 2)
        return even(w) to even(h)
    }

    private fun releaseEncoder() {
        val codec = encoder
        encoder = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        surface?.release()
        surface = null
    }

    private fun finishCapture() {
        if (stopping) return
        stopping = true
        viewport = null
        display?.release()
        display = null
        releaseEncoder()
        projection?.let {
            it.unregisterCallback(projectionCallback)
            it.stop()
        }
        projection = null
        frames.close()
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finishCapture()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(this, 0, Intent(this, ScreenCaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(if (allowControl) "Sharing screen and control with Mac" else "Sharing screen with Mac")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val TAG = "ScreenCapture"
        const val REQUEST_TOKEN = "screenRequestToken"
        const val ALLOW_CONTROL = "allowScreenControl"
        const val RESULT_CODE = "resultCode"
        const val RESULT_DATA = "resultData"
        private const val STOP = "com.cross.sync.STOP_SCREEN"
        private const val CHANNEL = "screen-sharing"
        private const val NOTIFICATION_ID = 8154
    }
}
