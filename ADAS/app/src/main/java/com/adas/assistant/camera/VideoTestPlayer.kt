package com.adas.assistant.camera

import android.graphics.Bitmap
import android.media.MediaFormat
import android.net.Uri
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.PlayerView
import com.adas.assistant.R
import com.adas.assistant.core.model.NormalizedRect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reusable double-buffer bitmap capturer that captures directly in raw video TextureView aspect
 * coordinates at 864px width so physical roadside signs remain sharp for OCR without hurting 35-48 FPS.
 */
private class DoubleBufferFrameCapturer {
    private var bufferA: Bitmap? = null
    private var bufferB: Bitmap? = null
    private var useA = true
    private var lastW = 0
    private var lastH = 0

    fun capture(surface: TextureView): Bitmap? {
        val surfaceW = surface.width
        val surfaceH = surface.height
        if (surfaceW <= 0 || surfaceH <= 0) return null

        val targetW = TARGET_CAPTURE_WIDTH.coerceAtMost(surfaceW)
        val targetH = ((targetW.toFloat() / surfaceW.toFloat()) * surfaceH.toFloat())
            .roundToInt()
            .coerceIn(120, MAX_CAPTURE_HEIGHT)

        if (bufferA == null || bufferB == null || lastW != targetW || lastH != targetH) {
            bufferA = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            bufferB = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            lastW = targetW
            lastH = targetH
        }

        val target = if (useA) bufferA else bufferB
        useA = !useA
        return target?.let { surface.getBitmap(it) }
    }

    fun release() {
        bufferA = null
        bufferB = null
        lastW = 0
        lastH = 0
    }

    companion object {
        private const val TARGET_CAPTURE_WIDTH = 864
        private const val MAX_CAPTURE_HEIGHT = 1600
    }
}

@OptIn(UnstableApi::class)
@Composable
fun VideoTestPlayer(
    videoUri: Uri?,
    isPlaying: Boolean,
    onFpsUpdated: (Int) -> Unit,
    onVideoViewportChanged: (NormalizedRect) -> Unit,
    modifier: Modifier = Modifier,
    frameConsumer: FrameConsumer? = null
) {
    val context = LocalContext.current

    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ALL
            volume = 0f
        }
    }

    val capturer = remember { DoubleBufferFrameCapturer() }
    val decodedFrameSequence = remember { AtomicLong(0L) }
    var nominalVideoFps by remember { mutableFloatStateOf(0f) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }
    var lastReportedViewport by remember { mutableStateOf<NormalizedRect?>(null) }
    var decodedVideoAspect by remember { mutableFloatStateOf(0f) }

    fun syncVideoViewport(forceReport: Boolean = false) {
        val pv = playerViewRef ?: return
        val tv = textureViewRef ?: return
        val pvW = pv.width.toFloat()
        val pvH = pv.height.toFloat()
        if (pvW <= 1f || pvH <= 1f || tv.width <= 1 || tv.height <= 1) return

        // Walk direct view hierarchy from TextureView up to PlayerView for exact relative bounds
        var relX = 0f
        var relY = 0f
        var cur: View? = tv
        var reachedPlayerView = false
        while (cur != null) {
            if (cur === pv) {
                reachedPlayerView = true
                break
            }
            relX += cur.x
            relY += cur.y
            cur = cur.parent as? View
        }

        var left: Float
        var top: Float
        var right: Float
        var bottom: Float

        if (reachedPlayerView) {
            left = (relX / pvW).coerceIn(0f, 1f)
            top = (relY / pvH).coerceIn(0f, 1f)
            right = ((relX + tv.width) / pvW).coerceIn(left, 1f)
            bottom = ((relY + tv.height) / pvH).coerceIn(top, 1f)
        } else {
            val pvLoc = IntArray(2)
            val tvLoc = IntArray(2)
            pv.getLocationInWindow(pvLoc)
            tv.getLocationInWindow(tvLoc)
            left = ((tvLoc[0] - pvLoc[0]).toFloat() / pvW).coerceIn(0f, 1f)
            top = ((tvLoc[1] - pvLoc[1]).toFloat() / pvH).coerceIn(0f, 1f)
            right = ((tvLoc[0] - pvLoc[0] + tv.width).toFloat() / pvW).coerceIn(left, 1f)
            bottom = ((tvLoc[1] - pvLoc[1] + tv.height).toFloat() / pvH).coerceIn(top, 1f)
        }

        // If AspectRatioFrameLayout hasn't settled TextureView yet (still full 0..1 container)
        // but ExoPlayer already knows the video's true aspect ratio, compute exact FitCenter rect.
        val containerAspect = pvW / pvH
        val isUnsettledFullContainer = (right - left) > 0.992f && (bottom - top) > 0.992f
        if (isUnsettledFullContainer && decodedVideoAspect > 0.05f &&
            abs(decodedVideoAspect - containerAspect) > 0.02f
        ) {
            val scale = min(pvW / decodedVideoAspect, pvH / 1f)
            val fittedW = decodedVideoAspect * scale
            val fittedH = scale
            val offX = (pvW - fittedW) * 0.5f
            val offY = (pvH - fittedH) * 0.5f
            left = (offX / pvW).coerceIn(0f, 1f)
            top = (offY / pvH).coerceIn(0f, 1f)
            right = ((offX + fittedW) / pvW).coerceIn(left, 1f)
            bottom = ((offY + fittedH) / pvH).coerceIn(top, 1f)
        }

        val measured = NormalizedRect(left, top, right, bottom)
        val prev = lastReportedViewport
        val changed = forceReport || prev == null ||
            abs(measured.left - prev.left) > 0.0015f ||
            abs(measured.top - prev.top) > 0.0015f ||
            abs(measured.right - prev.right) > 0.0015f ||
            abs(measured.bottom - prev.bottom) > 0.0015f
        if (changed) {
            lastReportedViewport = measured
            onVideoViewportChanged(measured)
        }
    }

    DisposableEffect(exoPlayer) {
        val frameMetadataListener = VideoFrameMetadataListener { _, _, format: Format, _: MediaFormat? ->
            decodedFrameSequence.incrementAndGet()
            if (format.frameRate > 1f && format.frameRate <= 240f) {
                nominalVideoFps = format.frameRate
            }
        }
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = if (videoSize.pixelWidthHeightRatio > 0f) {
                        videoSize.pixelWidthHeightRatio
                    } else {
                        1f
                    }
                    decodedVideoAspect = (videoSize.width.toFloat() * ratio) / videoSize.height.toFloat()
                    syncVideoViewport(forceReport = true)
                }
            }

            override fun onRenderedFirstFrame() {
                syncVideoViewport(forceReport = true)
            }
        }
        exoPlayer.setVideoFrameMetadataListener(frameMetadataListener)
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.clearVideoFrameMetadataListener(frameMetadataListener)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            capturer.release()
        }
    }

    LaunchedEffect(videoUri) {
        // Reset cached viewport & frame sequence so switching videos always re-publishes exact bounds & FPS
        lastReportedViewport = null
        decodedVideoAspect = 0f
        nominalVideoFps = 0f
        decodedFrameSequence.set(0L)
        if (videoUri != null) {
            exoPlayer.setMediaItem(MediaItem.fromUri(videoUri))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = isPlaying
            syncVideoViewport(forceReport = true)
        } else {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            onFpsUpdated(0)
        }
    }

    LaunchedEffect(isPlaying) {
        exoPlayer.playWhenReady = isPlaying
        if (!isPlaying) {
            onFpsUpdated(0)
        }
    }

    DisposableEffect(textureViewRef, playerViewRef) {
        val tv = textureViewRef
        val pv = playerViewRef
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncVideoViewport()
        }
        tv?.addOnLayoutChangeListener(listener)
        pv?.addOnLayoutChangeListener(listener)
        syncVideoViewport(forceReport = true)
        onDispose {
            tv?.removeOnLayoutChangeListener(listener)
            pv?.removeOnLayoutChangeListener(listener)
        }
    }

    LaunchedEffect(videoUri, isPlaying, textureViewRef, frameConsumer) {
        if (videoUri == null || !isPlaying) return@LaunchedEffect
        val fpsCounter = FpsCounter(
            onFpsMeasured = { measuredFps ->
                val maxVideoFps = if (nominalVideoFps > 1f) {
                    ceil(nominalVideoFps.toDouble()).toInt().coerceAtLeast(1)
                } else {
                    60
                }
                onFpsUpdated(measuredFps.coerceIn(0, maxVideoFps))
            }
        )
        var lastProcessedSeq = -1L
        var lastProcessedStTimestampNs = -1L
        var lastFallbackCaptureMs = 0L

        while (isActive) {
            syncVideoViewport()
            val nowMs = System.currentTimeMillis()
            val surface = textureViewRef
            if (frameConsumer != null && surface != null && surface.isAvailable) {
                val curSeq = decodedFrameSequence.get()
                val curStNs = surface.surfaceTexture?.timestamp ?: 0L
                val isNewUniqueVideoFrame = when {
                    curSeq > 0L -> curSeq != lastProcessedSeq
                    curStNs != 0L -> curStNs != lastProcessedStTimestampNs
                    else -> (nowMs - lastFallbackCaptureMs) >= 33L
                }

                if (isNewUniqueVideoFrame && frameConsumer.canAcceptFrame(nowMs)) {
                    val frame = capturer.capture(surface)
                    if (frame != null) {
                        lastProcessedSeq = curSeq
                        lastProcessedStTimestampNs = curStNs
                        lastFallbackCaptureMs = nowMs
                        frameConsumer.onFrame(frame, nowMs, ownsBitmap = false)
                        fpsCounter.tick(nowMs)
                    }
                }
            }
            delay(VIDEO_FRAME_POLL_MS)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val inflated = LayoutInflater.from(ctx).inflate(
                R.layout.view_video_player,
                null,
                false
            ) as PlayerView
            inflated.player = exoPlayer
            playerViewRef = inflated
            textureViewRef = inflated.videoSurfaceView as? TextureView
            inflated
        },
        update = { playerView ->
            if (playerView.player !== exoPlayer) {
                playerView.player = exoPlayer
            }
            playerViewRef = playerView
            val currentTexture = playerView.videoSurfaceView as? TextureView
            if (textureViewRef !== currentTexture) {
                textureViewRef = currentTexture
            }
            syncVideoViewport()
        }
    )
}

private const val VIDEO_FRAME_POLL_MS = 10L
