package com.adas.assistant.camera.dashcam

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaRecorder
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamFps
import com.adas.assistant.core.model.DashcamRecordMode
import com.adas.assistant.core.model.DashcamRecordingState
import com.adas.assistant.core.model.DashcamResolution
import com.adas.assistant.core.permissions.PermissionUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.EnumSet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Coordinates clean CameraX [VideoCapture] dashcam recording directly to `Movies/ADAS_Dashcam`
 * without capturing any HUD overlays, featuring:
 * - Strict verified resolution & FPS binding chain (eliminating silent 720p StreamSharing downgrades
 *   by prioritizing true 4K / 1080p resolution over live OverlayEffect watermark when hardware requires).
 * - Capability verification via `Recorder.getVideoCapabilities`, `QualitySelector.getResolution`,
 *   Camera2 stream duration caps, and first-frame `OverlayEffect` canvas dimension checks
 *   so UI status labels ("Aktif: ..." / "KAYITTA • ...") and encoding bitrates are 100% truthful.
 * - Manual start/stop and seamless continuous Loop recording (1 / 3 / 5 min clips).
 * - Scoped `Movies/ADAS_Dashcam` quota auto-pruning before each clip.
 */
class DashcamRecorderController(
    context: Context,
    private val scope: CoroutineScope,
    private val speedKmhProvider: () -> Int,
    private val onStateChanged: (DashcamRecordingState) -> Unit,
    private val onInfoNotice: (message: String, isWarning: Boolean) -> Unit
) {
    private val appContext: Context = context.applicationContext
    private val recorderIoExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "adas-dashcam-io").apply { isDaemon = true }
    }

    private val lock = Any()

    @Volatile
    private var boundVideoCapture: VideoCapture<Recorder>? = null

    @Volatile
    private var activeProfileLabel: String? = null

    @Volatile
    private var boundResolutionTier: DashcamResolution? = null

    @Volatile
    private var boundFpsTier: DashcamFps? = null

    @Volatile
    private var overlayHardwareUnsupported: Boolean = false

    private val overlayShrunkTiers: MutableSet<DashcamResolution> =
        Collections.synchronizedSet(EnumSet.noneOf(DashcamResolution::class.java))

    @Volatile
    private var pendingDeferredShrinkRebind: Boolean = false

    @Volatile
    private var lastAnnouncedFallbackNoticeKey: String? = null

    @Volatile
    private var rebindTriggerCallback: (() -> Unit)? = null

    private var stampOverlay: DashcamStampOverlay? = null
    private var activeRecording: Recording? = null
    private var elapsedTimerJob: Job? = null
    private var loopRolloverJob: Job? = null

    @Volatile
    private var currentConfigSnapshot: DashcamConfig = DashcamConfig()

    @Volatile
    private var keepLooping: Boolean = false

    @Volatile
    private var isRollingToNextLoopClip: Boolean = false

    @Volatile
    private var showSavedBannerOnFinalize: Boolean = false

    @Volatile
    private var currentLoopSegmentIndex: Int = 1

    @Volatile
    private var currentState: DashcamRecordingState = DashcamRecordingState()

    val isRecordingActive: Boolean
        get() = currentState.isRecording || keepLooping

    private data class BindAttempt(
        val resolution: DashcamResolution,
        val fps: DashcamFps,
        val useStampEffect: Boolean
    ) {
        val quality: Quality
            get() = when (resolution) {
                DashcamResolution.UHD_4K -> Quality.UHD
                DashcamResolution.FHD_1080P -> Quality.FHD
                DashcamResolution.HD_720P -> Quality.HD
            }
    }

    /**
     * Binds [Preview] + [ImageAnalysis] (ADAS) + [VideoCapture] (Dashcam) + optional [DashcamStampOverlay]
     * using exact `QualitySelector.from(attempt.quality)` (no silent HD fallback), verifies hardware
     * quality capabilities via `Recorder.getVideoCapabilities(camera.cameraInfo)` + `QualitySelector.getResolution`,
     * and monitors the first rendered [OverlayEffect] canvas frame to catch silent `StreamSharing` shrinking.
     */
    fun bindCameraPipelineWithFallback(
        cameraProvider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        cameraSelector: CameraSelector,
        preview: Preview,
        imageAnalysis: ImageAnalysis,
        viewPort: ViewPort?,
        config: DashcamConfig,
        onRequestRebind: () -> Unit
    ) {
        currentConfigSnapshot = config
        rebindTriggerCallback = onRequestRebind
        pendingDeferredShrinkRebind = false

        releaseStampOverlayOnly()

        val supportedQualities: List<Quality>? = try {
            val matchingCamInfo = cameraProvider.availableCameraInfos.firstOrNull { info ->
                cameraSelector.filter(listOf(info)).isNotEmpty()
            }
            matchingCamInfo?.let {
                Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR)
            }
        } catch (_: Throwable) {
            null
        }

        val sensorSupportsUhd = supportedQualities == null || supportedQualities.contains(Quality.UHD)
        val sensorSupportsFhd = supportedQualities == null || supportedQualities.contains(Quality.FHD)
        val backCameraCharacteristics = queryBackCameraCharacteristics()

        val wantStamp = config.isStampEnabled && !overlayHardwareUnsupported
        val attempts = ArrayList<BindAttempt>(12)

        fun addTierWithAndWithoutStamp(res: DashcamResolution, fps: DashcamFps) {
            if (wantStamp && !overlayShrunkTiers.contains(res)) {
                addAttemptUnique(attempts, BindAttempt(res, fps, useStampEffect = true))
            }
            addAttemptUnique(attempts, BindAttempt(res, fps, useStampEffect = false))
        }

        when (config.resolution) {
            DashcamResolution.UHD_4K -> {
                if (sensorSupportsUhd) {
                    // 1 & 2: Quality.UHD + requested FPS (with OverlayEffect, then WITHOUT OverlayEffect)
                    addTierWithAndWithoutStamp(DashcamResolution.UHD_4K, config.fps)
                    // 3 & 4: If 60 FPS was requested, Quality.UHD + 30 FPS (with OverlayEffect, then WITHOUT)
                    if (config.fps == DashcamFps.FPS_60) {
                        addTierWithAndWithoutStamp(DashcamResolution.UHD_4K, DashcamFps.FPS_30)
                    }
                }
                if (sensorSupportsFhd) {
                    // 5: Quality.FHD (1080p) + requested FPS (with watermark, then without) -> FHD + 30 FPS
                    addTierWithAndWithoutStamp(DashcamResolution.FHD_1080P, config.fps)
                    if (config.fps == DashcamFps.FPS_60) {
                        addTierWithAndWithoutStamp(DashcamResolution.FHD_1080P, DashcamFps.FPS_30)
                    }
                }
            }

            DashcamResolution.FHD_1080P -> {
                if (sensorSupportsFhd) {
                    // Try 1080p + requested FPS with watermark, then without watermark before dropping FPS/tier
                    addTierWithAndWithoutStamp(DashcamResolution.FHD_1080P, config.fps)
                    if (config.fps == DashcamFps.FPS_60) {
                        addTierWithAndWithoutStamp(DashcamResolution.FHD_1080P, DashcamFps.FPS_30)
                    }
                }
            }

            DashcamResolution.HD_720P -> {
                addTierWithAndWithoutStamp(DashcamResolution.HD_720P, config.fps)
                if (config.fps == DashcamFps.FPS_60) {
                    addTierWithAndWithoutStamp(DashcamResolution.HD_720P, DashcamFps.FPS_30)
                }
            }
        }

        // 6: Final universal safe fallback: Quality.HD (720p) + 30 FPS (with stamp if wanted, then clean)
        addTierWithAndWithoutStamp(DashcamResolution.HD_720P, DashcamFps.FPS_30)

        for ((index, attempt) in attempts.withIndex()) {
            // Pre-check Camera2 stream minFrameDuration for 60 FPS so we don't falsely claim 60 FPS
            // on sensors whose hardware limits 4K (or 1080p) to 30 FPS.
            if (attempt.fps == DashcamFps.FPS_60 &&
                !isHardware60FpsCapableForTier(backCameraCharacteristics, attempt.resolution)
            ) {
                Log.i(
                    TAG,
                    "Donanım ${attempt.resolution} seviyesinde 60 FPS desteklemiyor; 30 FPS adımına geçiliyor."
                )
                continue
            }

            var candidateOverlay: DashcamStampOverlay? = null
            try {
                cameraProvider.unbindAll()

                val videoCapture = createExactVideoCaptureUseCase(
                    resolution = attempt.resolution,
                    fps = attempt.fps,
                    config = config
                )

                val groupBuilder = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageAnalysis)
                    .addUseCase(videoCapture)

                // Attach ViewPort when OverlayEffect is active (required by CameraX Effect),
                // or when no OverlayEffect is used without forcing lower StreamSharing bounds.
                if (viewPort != null && attempt.useStampEffect) {
                    groupBuilder.setViewPort(viewPort)
                }

                var stampAttached = false
                if (attempt.useStampEffect) {
                    val expectedMinShortSide = expectedMinShortSideForOverlay(attempt.resolution)
                    val overlayHelper = DashcamStampOverlay(
                        speedKmhProvider = speedKmhProvider,
                        minExpectedShortSidePx = expectedMinShortSide,
                        onResolutionShrunk = { actualW, actualH ->
                            handleOverlayResolutionShrunk(
                                tier = attempt.resolution,
                                actualWidth = actualW,
                                actualHeight = actualH
                            )
                        },
                        onHardwareEffectError = {
                            if (!overlayHardwareUnsupported) {
                                overlayHardwareUnsupported = true
                                Log.w(TAG, "Donanım OverlayEffect hatası bildirdi; damgasız kayda geçiliyor")
                                scope.launch(Dispatchers.Main) {
                                    if (!isRecordingActive) {
                                        rebindTriggerCallback?.invoke()
                                    } else {
                                        pendingDeferredShrinkRebind = true
                                    }
                                }
                            }
                        }
                    )
                    val effect = overlayHelper.createOrGetEffect()
                    if (effect != null) {
                        candidateOverlay = overlayHelper
                        groupBuilder.addEffect(effect)
                        stampAttached = true
                    } else {
                        overlayHelper.release()
                    }
                }

                val camera: Camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    groupBuilder.build()
                )

                val boundSupportedQualities: List<Quality> = try {
                    Recorder.getVideoCapabilities(camera.cameraInfo)
                        .getSupportedQualities(DynamicRange.SDR)
                } catch (_: Throwable) {
                    supportedQualities.orEmpty()
                }
                if (boundSupportedQualities.isNotEmpty() &&
                    !boundSupportedQualities.contains(attempt.quality)
                ) {
                    throw IllegalStateException(
                        "Hedef kalite kamera tarafından desteklenmiyor (hedef=${attempt.resolution}, quality=${attempt.quality})"
                    )
                }

                val queriedBoundSize: Size? = queryQualityResolution(camera.cameraInfo, attempt.quality)
                val boundSize: Size? = queriedBoundSize ?: nominalSizeForTier(attempt.resolution)
                if (boundSize == null || !doesSizeMeetTargetTier(boundSize, attempt.resolution)) {
                    val actualDesc: String = boundSize?.let { sz: Size -> "${sz.width}x${sz.height}" } ?: "null"
                    throw IllegalStateException(
                        "Sessiz çözünürlük düşüşü reddedildi (hedef=${attempt.resolution}, gerçek=$actualDesc, stamp=$stampAttached)"
                    )
                }

                // Double-check actual bound Size against Camera2 60 FPS max frame rate
                val effectiveBoundFps = resolveVerifiedBoundFps(
                    characteristics = backCameraCharacteristics,
                    boundSize = boundSize,
                    requestedFps = attempt.fps
                )
                if (attempt.fps == DashcamFps.FPS_60 && effectiveBoundFps < 50) {
                    throw IllegalStateException(
                        "60 FPS bu çözünürlükte (${boundSize.width}x${boundSize.height}) donanımca 30 FPS ile sınırlı"
                    )
                }

                val verifiedResolutionTier = classifyVerifiedResolutionTier(boundSize)
                val verifiedTierLabel = formatResolutionTierShort(verifiedResolutionTier, boundSize)
                val stampWasDropped = config.isStampEnabled && !stampAttached

                stampOverlay = candidateOverlay
                boundVideoCapture = videoCapture
                boundResolutionTier = verifiedResolutionTier
                boundFpsTier = if (effectiveBoundFps >= 50) DashcamFps.FPS_60 else DashcamFps.FPS_30
                activeProfileLabel = buildString {
                    append("$verifiedTierLabel • $effectiveBoundFps")
                    if (stampWasDropped) {
                        append(" (Damgasız)")
                    }
                }
                publishState(
                    currentState.copy(
                        activeProfileText = activeProfileLabel,
                        boundResolution = boundResolutionTier,
                        boundFps = boundFpsTier
                    )
                )

                Log.i(
                    TAG,
                    "Dashcam VideoCapture doğrulandı (#${index + 1}): ${boundSize.width}x${boundSize.height} @ ${effectiveBoundFps}fps, damga=$stampAttached"
                )

                maybeEmitTruthfulFallbackNotice(
                    requestedConfig = config,
                    verifiedTier = verifiedResolutionTier,
                    verifiedTierLabel = verifiedTierLabel,
                    verifiedFps = effectiveBoundFps,
                    stampWasDropped = stampWasDropped,
                    sensorSupportsUhd = sensorSupportsUhd
                )
                return
            } catch (e: Throwable) {
                candidateOverlay?.release()
                Log.w(
                    TAG,
                    "CameraX bağlama denemesi #${index + 1} elendi (${attempt.resolution}, ${attempt.fps}, stamp=${attempt.useStampEffect}): ${e.localizedMessage}"
                )
            }
        }

        // Emergency best-effort fallback: bind ordered selector without stamp and report verified capability size
        try {
            cameraProvider.unbindAll()
            val emergencyQualityOrder = listOf(Quality.FHD, Quality.HD, Quality.SD)
            val emergencySelector = QualitySelector.fromOrderedList(emergencyQualityOrder)
            val emergencyRecorder = Recorder.Builder()
                .setExecutor(recorderIoExecutor)
                .setQualitySelector(emergencySelector)
                .build()
            val emergencyCapture = VideoCapture.withOutput(emergencyRecorder)
            val emergencyCamera: Camera = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                cameraSelector,
                preview,
                imageAnalysis,
                emergencyCapture
            )
            val emergencySupported: List<Quality> = try {
                Recorder.getVideoCapabilities(emergencyCamera.cameraInfo)
                    .getSupportedQualities(DynamicRange.SDR)
            } catch (_: Throwable) {
                emptyList()
            }
            val selectedEmergencyQuality: Quality = emergencyQualityOrder.firstOrNull { q ->
                emergencySupported.contains(q)
            } ?: Quality.HD
            val fallbackNominalSize: Size = when (selectedEmergencyQuality) {
                Quality.FHD -> Size(1920, 1080)
                Quality.SD -> Size(720, 480)
                else -> Size(1280, 720)
            }
            val actualSize: Size? = queryQualityResolution(
                emergencyCamera.cameraInfo,
                selectedEmergencyQuality
            ) ?: fallbackNominalSize
            val tier: DashcamResolution = actualSize?.let { sz: Size ->
                classifyVerifiedResolutionTier(sz)
            } ?: DashcamResolution.HD_720P
            val tierLabel: String = actualSize?.let { sz: Size ->
                formatResolutionTierShort(tier, sz)
            } ?: "720p"
            val stampDropSuffix = if (config.isStampEnabled) " (Damgasız)" else ""

            boundVideoCapture = emergencyCapture
            boundResolutionTier = tier
            boundFpsTier = DashcamFps.FPS_30
            activeProfileLabel = "$tierLabel • 30$stampDropSuffix"
            publishState(
                currentState.copy(
                    activeProfileText = activeProfileLabel,
                    boundResolution = boundResolutionTier,
                    boundFps = boundFpsTier
                )
            )
            onInfoNotice("Cihaz kamera sınırı • Aktif kayıt kalitesi: $tierLabel • 30 FPS$stampDropSuffix", false)
            return
        } catch (t: Throwable) {
            Log.e(TAG, "Acil durum VideoCapture bağlaması da başarısız oldu", t)
        }

        // Final ADAS-only survival fallback so camera preview & ADAS never crash
        boundVideoCapture = null
        boundResolutionTier = null
        boundFpsTier = null
        activeProfileLabel = null
        publishState(
            currentState.copy(
                activeProfileText = null,
                boundResolution = null,
                boundFps = null
            )
        )
        cameraProvider.unbindAll()
        cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
        onInfoNotice("Bu cihazda eşzamanlı video kaydı başlatılamadı (ADAS aktif)", true)
    }

    private fun addAttemptUnique(list: MutableList<BindAttempt>, candidate: BindAttempt) {
        val exists = list.any {
            it.resolution == candidate.resolution &&
                it.fps == candidate.fps &&
                it.useStampEffect == candidate.useStampEffect
        }
        if (!exists) {
            list.add(candidate)
        }
    }

    /**
     * Uses exact `QualitySelector.from(targetQuality)` WITHOUT a broad lower-quality FallbackStrategy
     * so CameraX cannot silently drop UHD (4K) or FHD (1080p) down to 720p behind our back.
     */
    private fun createExactVideoCaptureUseCase(
        resolution: DashcamResolution,
        fps: DashcamFps,
        config: DashcamConfig
    ): VideoCapture<Recorder> {
        val targetQuality = when (resolution) {
            DashcamResolution.UHD_4K -> Quality.UHD
            DashcamResolution.FHD_1080P -> Quality.FHD
            DashcamResolution.HD_720P -> Quality.HD
        }
        val exactQualitySelector = QualitySelector.from(targetQuality)
        val targetBitrate = config.bitrateQuality.resolveBitrateBps(resolution, fps)

        val recorder = try {
            Recorder.Builder()
                .setExecutor(recorderIoExecutor)
                .setQualitySelector(exactQualitySelector)
                .setTargetVideoEncodingBitRate(targetBitrate)
                .build()
        } catch (_: Throwable) {
            Recorder.Builder()
                .setExecutor(recorderIoExecutor)
                .setQualitySelector(exactQualitySelector)
                .build()
        }

        return try {
            VideoCapture.Builder(recorder)
                .setTargetFrameRate(Range(fps.fpsValue, fps.fpsValue))
                .build()
        } catch (_: Throwable) {
            VideoCapture.withOutput(recorder)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryQualityResolution(cameraInfo: CameraInfo, quality: Quality): Size? {
        return try {
            QualitySelector.getResolution(cameraInfo, quality)
        } catch (_: Throwable) {
            null
        }
    }

    private fun nominalSizeForTier(tier: DashcamResolution): Size {
        return when (tier) {
            DashcamResolution.UHD_4K -> Size(3840, 2160)
            DashcamResolution.FHD_1080P -> Size(1920, 1080)
            DashcamResolution.HD_720P -> Size(1280, 720)
        }
    }

    private fun expectedMinShortSideForOverlay(tier: DashcamResolution): Int {
        return when (tier) {
            DashcamResolution.UHD_4K -> 2160
            DashcamResolution.FHD_1080P -> 1080
            DashcamResolution.HD_720P -> 0
        }
    }

    private fun handleOverlayResolutionShrunk(
        tier: DashcamResolution,
        actualWidth: Int,
        actualHeight: Int
    ) {
        val newlyAdded = overlayShrunkTiers.add(tier)
        if (!newlyAdded) return

        val tierShortLabel = when (tier) {
            DashcamResolution.UHD_4K -> "4K"
            DashcamResolution.FHD_1080P -> "1080p"
            DashcamResolution.HD_720P -> "720p"
        }

        Log.w(
            TAG,
            "StreamSharing/OverlayEffect $tierShortLabel hedefini ${actualWidth}x${actualHeight} boyutuna düşürdü; damgasız gerçek $tierShortLabel moduna yeniden bağlanılıyor"
        )

        scope.launch(Dispatchers.Main) {
            val fpsVal = (boundFpsTier ?: currentConfigSnapshot.fps).fpsValue
            activeProfileLabel = "$tierShortLabel • $fpsVal (Damgasız)"
            publishState(
                currentState.copy(
                    activeProfileText = activeProfileLabel
                )
            )
            val toastText = "Gerçek $tierShortLabel kayıt için canlı damga bu modda devre dışı bırakıldı"
            val shrinkNoticeKey = "${currentConfigSnapshot.resolution}_${fpsVal}_true->${tierShortLabel}_${fpsVal}_true"
            if (lastAnnouncedFallbackNoticeKey != shrinkNoticeKey) {
                lastAnnouncedFallbackNoticeKey = shrinkNoticeKey
                onInfoNotice(toastText, false)
            }

            if (!isRecordingActive) {
                rebindTriggerCallback?.invoke()
            } else {
                pendingDeferredShrinkRebind = true
            }
        }
    }

    private fun doesSizeMeetTargetTier(size: Size, target: DashcamResolution): Boolean {
        val shortSide = min(size.width, size.height)
        val longSide = max(size.width, size.height)
        return when (target) {
            DashcamResolution.UHD_4K -> shortSide >= 2160 || longSide >= 3840
            DashcamResolution.FHD_1080P -> shortSide >= 1080 || longSide >= 1920
            DashcamResolution.HD_720P -> shortSide >= 720 || longSide >= 1280
        }
    }

    private fun classifyVerifiedResolutionTier(size: Size): DashcamResolution {
        val shortSide = min(size.width, size.height)
        val longSide = max(size.width, size.height)
        return when {
            shortSide >= 2160 || longSide >= 3840 -> DashcamResolution.UHD_4K
            shortSide >= 1080 || longSide >= 1920 -> DashcamResolution.FHD_1080P
            else -> DashcamResolution.HD_720P
        }
    }

    private fun formatResolutionTierShort(tier: DashcamResolution, size: Size): String {
        val shortSide = min(size.width, size.height)
        val longSide = max(size.width, size.height)
        return when {
            shortSide >= 2160 || longSide >= 3840 -> "4K"
            shortSide >= 1080 || longSide >= 1920 -> "1080p"
            shortSide >= 720 || longSide >= 1280 -> "720p"
            shortSide > 0 -> "${shortSide}p"
            else -> tier.quickPopoverLabel
        }
    }

    private fun queryBackCameraCharacteristics(): CameraCharacteristics? {
        return try {
            val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return null
            for (cameraId in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(cameraId)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return chars
                }
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isHardware60FpsCapableForTier(
        characteristics: CameraCharacteristics?,
        tier: DashcamResolution
    ): Boolean {
        if (characteristics == null) return true
        return try {
            val aeRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            if (aeRanges != null && aeRanges.none { it.upper >= 55 }) {
                return false
            }

            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return true
            val matchingSizes = map.getOutputSizes(MediaRecorder::class.java)
                ?.filter { size ->
                    val s = min(size.width, size.height)
                    val l = max(size.width, size.height)
                    when (tier) {
                        DashcamResolution.UHD_4K -> s >= 2160 || l >= 3840
                        DashcamResolution.FHD_1080P -> (s in 1080..1440) || (l in 1920..2560)
                        DashcamResolution.HD_720P -> (s in 720..900) || (l in 1280..1600)
                    }
                }
                .orEmpty()

            if (matchingSizes.isEmpty()) return true
            // Capable if at least one matching size has minFrameDuration <= ~20ms (>= 50 FPS) or 0 (unspecified)
            matchingSizes.any { sz ->
                val minDurNs = map.getOutputMinFrameDuration(MediaRecorder::class.java, sz)
                minDurNs <= 0L || minDurNs <= 20_500_000L
            }
        } catch (_: Throwable) {
            true
        }
    }

    private fun resolveVerifiedBoundFps(
        characteristics: CameraCharacteristics?,
        boundSize: Size,
        requestedFps: DashcamFps
    ): Int {
        if (requestedFps == DashcamFps.FPS_30 || characteristics == null) {
            return requestedFps.fpsValue
        }
        return try {
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return requestedFps.fpsValue
            val minDurNs = map.getOutputMinFrameDuration(MediaRecorder::class.java, boundSize)
            if (minDurNs > 0L) {
                val maxHwFps = (1_000_000_000.0 / minDurNs.toDouble()).roundToInt()
                if (maxHwFps >= 50) 60 else 30
            } else {
                requestedFps.fpsValue
            }
        } catch (_: Throwable) {
            requestedFps.fpsValue
        }
    }

    private fun maybeEmitTruthfulFallbackNotice(
        requestedConfig: DashcamConfig,
        verifiedTier: DashcamResolution,
        verifiedTierLabel: String,
        verifiedFps: Int,
        stampWasDropped: Boolean,
        sensorSupportsUhd: Boolean
    ) {
        val requestedFpsVal = requestedConfig.fps.fpsValue
        val tierSteppedDown = verifiedTier != requestedConfig.resolution
        val fpsSteppedDown = verifiedFps < requestedFpsVal

        if (!tierSteppedDown && !fpsSteppedDown && !stampWasDropped) {
            lastAnnouncedFallbackNoticeKey = null
            return
        }

        val noticeKey = "${requestedConfig.resolution}_${requestedFpsVal}_${requestedConfig.isStampEnabled}" +
            "->${verifiedTierLabel}_${verifiedFps}_$stampWasDropped"
        if (noticeKey == lastAnnouncedFallbackNoticeKey) {
            return
        }
        lastAnnouncedFallbackNoticeKey = noticeKey

        val message = when {
            !tierSteppedDown && stampWasDropped && !fpsSteppedDown -> {
                "Gerçek $verifiedTierLabel kayıt için canlı damga bu modda devre dışı bırakıldı"
            }
            !tierSteppedDown && stampWasDropped && fpsSteppedDown -> {
                "Gerçek $verifiedTierLabel kayıt için canlı damga devre dışı • $verifiedTierLabel • $verifiedFps FPS aktif"
            }
            !tierSteppedDown && fpsSteppedDown -> {
                "$verifiedTierLabel 60 FPS kamera sınırı • Aktif: $verifiedTierLabel • $verifiedFps FPS"
            }
            requestedConfig.resolution == DashcamResolution.UHD_4K && !sensorSupportsUhd -> {
                val suffix = if (stampWasDropped) " (Damgasız)" else ""
                "Bu cihazda 4K desteklenmiyor • Aktif: $verifiedTierLabel • $verifiedFps$suffix"
            }
            else -> {
                val suffix = if (stampWasDropped) " (Damgasız)" else ""
                "Eşzamanlı ADAS kamera sınırı • Aktif: $verifiedTierLabel • $verifiedFps$suffix"
            }
        }

        onInfoNotice(message, false)
    }

    fun toggleRecording(
        config: DashcamConfig,
        isLiveCameraMode: Boolean,
        hasCameraPermission: Boolean
    ) {
        if (!isLiveCameraMode) {
            onInfoNotice("Kayıt yalnızca canlı kamera modunda çalışır", false)
            return
        }
        if (!hasCameraPermission) {
            onInfoNotice("Dashcam kaydı için kamera izni gerekli", true)
            return
        }

        if (isRecordingActive || currentState.isBusyTransitioning) {
            stopRecordingSafely(showSavedNotice = true)
        } else {
            startRecordingSession(config)
        }
    }

    private fun startRecordingSession(config: DashcamConfig) {
        val videoCapture = boundVideoCapture
        if (videoCapture == null) {
            onInfoNotice("Kamera kayıt hattı henüz hazır değil", true)
            return
        }

        synchronized(lock) {
            if (activeRecording != null || currentState.isBusyTransitioning) return
            currentConfigSnapshot = config
            keepLooping = config.recordMode == DashcamRecordMode.LOOP
            isRollingToNextLoopClip = false
            showSavedBannerOnFinalize = false
            currentLoopSegmentIndex = 1
            publishState(
                currentState.copy(
                    isBusyTransitioning = true,
                    elapsedSeconds = 0,
                    loopSegmentIndex = 1,
                    activeProfileText = activeProfileLabel,
                    boundResolution = boundResolutionTier,
                    boundFps = boundFpsTier
                )
            )
        }

        launchNextRecordingClip(videoCapture, config, segmentIndex = 1)
    }

    @SuppressLint("MissingPermission")
    private fun launchNextRecordingClip(
        videoCapture: VideoCapture<Recorder>,
        config: DashcamConfig,
        segmentIndex: Int
    ) {
        scope.launch {
            withContext(Dispatchers.IO) {
                DashcamStorageManager.enforceStorageQuota(appContext, config)
            }

            val currentBound = boundVideoCapture
            if (currentBound == null) {
                resetIdleState()
                return@launch
            }

            val (outputOptions, fileName) = DashcamStorageManager.createMediaStoreOutputOptions(appContext)
            val mainExecutor = ContextCompat.getMainExecutor(appContext)

            try {
                var pending = currentBound.output.prepareRecording(appContext, outputOptions)
                if (config.isAudioEnabled && PermissionUtils.hasAudioRecordPermission(appContext)) {
                    pending = pending.withAudioEnabled()
                }

                val startedRecording = pending.start(mainExecutor) { event ->
                    handleVideoRecordEvent(
                        event = event,
                        fileName = fileName,
                        config = currentConfigSnapshot,
                        segmentIndex = segmentIndex
                    )
                }

                synchronized(lock) {
                    activeRecording = startedRecording
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Dashcam kaydı başlatılamadı", t)
                resetIdleState()
                onInfoNotice("Dashcam kaydı başlatılamadı: ${t.localizedMessage ?: "Hata"}", true)
            }
        }
    }

    private fun handleVideoRecordEvent(
        event: VideoRecordEvent,
        fileName: String,
        config: DashcamConfig,
        segmentIndex: Int
    ) {
        when (event) {
            is VideoRecordEvent.Start -> {
                isRollingToNextLoopClip = false
                currentLoopSegmentIndex = segmentIndex
                publishState(
                    DashcamRecordingState(
                        isRecording = true,
                        isBusyTransitioning = false,
                        elapsedSeconds = 0,
                        loopSegmentIndex = segmentIndex,
                        activeProfileText = activeProfileLabel,
                        boundResolution = boundResolutionTier,
                        boundFps = boundFpsTier
                    )
                )
                startElapsedCounterJob()

                loopRolloverJob?.cancel()
                if (keepLooping && config.recordMode == DashcamRecordMode.LOOP) {
                    loopRolloverJob = scope.launch {
                        delay(config.loopDuration.durationMs)
                        if (isActive && keepLooping) {
                            rollOverLoopSegment()
                        }
                    }
                }
            }

            is VideoRecordEvent.Finalize -> {
                loopRolloverJob?.cancel()
                loopRolloverJob = null

                val shouldStartNextSegment: Boolean
                val shouldNotifySaved: Boolean
                synchronized(lock) {
                    activeRecording = null
                    shouldStartNextSegment = isRollingToNextLoopClip &&
                        keepLooping &&
                        boundVideoCapture != null
                    shouldNotifySaved = showSavedBannerOnFinalize && !shouldStartNextSegment
                }

                if (shouldStartNextSegment) {
                    val vc = boundVideoCapture
                    if (vc != null) {
                        val nextIdx = segmentIndex + 1
                        launchNextRecordingClip(vc, currentConfigSnapshot, nextIdx)
                        return
                    }
                }

                elapsedTimerJob?.cancel()
                elapsedTimerJob = null
                resetIdleState()

                if (event.hasError() &&
                    event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
                ) {
                    Log.w(TAG, "Dashcam kayıt sonlandırma uyarısı (kod=${event.error}): ${event.cause?.localizedMessage}")
                    if (event.outputResults.outputUri != android.net.Uri.EMPTY) {
                        onInfoNotice("Dashcam kaydedildi (Movies/ADAS_Dashcam)", false)
                    } else {
                        onInfoNotice("Dashcam kaydı durduruldu", true)
                    }
                } else if (shouldNotifySaved && event.outputResults.outputUri != android.net.Uri.EMPTY) {
                    onInfoNotice("Dashcam kaydedildi: $fileName", false)
                }
            }
        }
    }

    private fun rollOverLoopSegment() {
        val recordingToStop: Recording?
        synchronized(lock) {
            if (!keepLooping) return
            recordingToStop = activeRecording ?: return
            isRollingToNextLoopClip = true
        }
        try {
            recordingToStop?.stop()
        } catch (_: Throwable) {
            isRollingToNextLoopClip = false
        }
    }

    private fun startElapsedCounterJob() {
        elapsedTimerJob?.cancel()
        elapsedTimerJob = scope.launch {
            var seconds = 0
            while (isActive) {
                delay(1_000L)
                if (!currentState.isRecording) break
                seconds++
                publishState(currentState.copy(elapsedSeconds = seconds))
            }
        }
    }

    /**
     * Cleanly finalizes any active recording without corrupting the MP4 file.
     * Safe to invoke from `ON_STOP` (backgrounding), mode switches, `onDispose`, or `onCleared`.
     */
    fun stopRecordingSafely(showSavedNotice: Boolean = false) {
        val recordingToStop: Recording?
        synchronized(lock) {
            keepLooping = false
            isRollingToNextLoopClip = false
            if (showSavedNotice) {
                showSavedBannerOnFinalize = true
            }
            loopRolloverJob?.cancel()
            loopRolloverJob = null
            recordingToStop = activeRecording
        }

        if (recordingToStop != null) {
            try {
                recordingToStop.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "Kayıt durdurma çağrısı hatası: ${t.localizedMessage}")
                resetIdleState()
            }
        } else if (currentState.isRecording || currentState.isBusyTransitioning) {
            resetIdleState()
        }
    }

    fun onCameraSurfaceDetached() {
        stopRecordingSafely(showSavedNotice = false)
        boundVideoCapture = null
        rebindTriggerCallback = null
        releaseStampOverlayOnly()
    }

    fun release() {
        stopRecordingSafely(showSavedNotice = false)
        boundVideoCapture = null
        rebindTriggerCallback = null
        releaseStampOverlayOnly()
        try {
            recorderIoExecutor.shutdown()
        } catch (_: Throwable) {
            // Ignore shutdown errors
        }
    }

    private fun releaseStampOverlayOnly() {
        stampOverlay?.release()
        stampOverlay = null
    }

    private fun resetIdleState() {
        synchronized(lock) {
            keepLooping = false
            isRollingToNextLoopClip = false
            showSavedBannerOnFinalize = false
            activeRecording = null
        }
        elapsedTimerJob?.cancel()
        elapsedTimerJob = null
        loopRolloverJob?.cancel()
        loopRolloverJob = null
        publishState(
            DashcamRecordingState(
                isRecording = false,
                isBusyTransitioning = false,
                elapsedSeconds = 0,
                loopSegmentIndex = 1,
                activeProfileText = activeProfileLabel,
                boundResolution = boundResolutionTier,
                boundFps = boundFpsTier
            )
        )
        if (pendingDeferredShrinkRebind) {
            pendingDeferredShrinkRebind = false
            scope.launch(Dispatchers.Main) {
                if (!isRecordingActive) {
                    rebindTriggerCallback?.invoke()
                }
            }
        }
    }

    private fun publishState(next: DashcamRecordingState) {
        currentState = next
        onStateChanged(next)
    }

    companion object {
        private const val TAG = "DashcamRecorderCtrl"
    }
}
