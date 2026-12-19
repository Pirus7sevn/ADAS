package com.adas.assistant.core.model

import android.content.IntentSender
import android.net.Uri
import com.adas.assistant.dashcam.DashcamVideoItem

enum class InputSourceMode {
    LIVE_CAMERA,
    VIDEO_TEST
}

enum class PreviewScaleMode {
    FILL_CENTER,
    FIT_CENTER
}

enum class GpsSignalState {
    PERMISSION_MISSING,
    SEARCHING,
    ACTIVE,
    SIMULATED,
    UNAVAILABLE
}

enum class AlertSeverity {
    INFO,
    WARNING,
    CRITICAL
}

enum class AlertType {
    NONE,
    FORWARD_COLLISION,
    LANE_DEPARTURE_LEFT,
    LANE_DEPARTURE_RIGHT,
    OVERSPEED
}

enum class DistanceZone {
    DANGER,  // < 15m
    CAUTION, // 15m .. 30m
    SAFE     // > 30m
}

data class NormalizedPoint(
    val x: Float,
    val y: Float
)

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

data class LaneLine(
    val bottom: NormalizedPoint,
    val top: NormalizedPoint,
    val isDeparting: Boolean = false,
    val confidenceAlpha: Float = 1.0f
)

data class LaneState(
    val leftLine: LaneLine? = null,
    val rightLine: LaneLine? = null,
    val isLeftDeparting: Boolean = false,
    val isRightDeparting: Boolean = false,
    val drawTopLimitY: Float = 0.62f,
    val calibratedCenterX: Float = 0.50f
) {
    val isAnyDeparting: Boolean get() = isLeftDeparting || isRightDeparting
    val hasDetectedLines: Boolean get() = leftLine != null || rightLine != null
}

data class DetectedSignCandidate(
    val normalizedBox: NormalizedRect,
    val recognizedSpeedKmh: Int? = null,
    val timestampMs: Long = 0L
)

data class SpeedLimitState(
    val activeLimitKmh: Int? = null,
    val lastDetectedAtMs: Long = 0L,
    val confidenceAlpha: Float = 1.0f,
    val isOverspeeding: Boolean = false,
    val debugCandidates: List<DetectedSignCandidate> = emptyList()
)

data class DetectedVehicle(
    val label: String,
    val displayLabel: String,
    val confidence: Float,
    val normalizedBox: NormalizedRect,
    val distanceMeters: Float,
    val zone: DistanceZone,
    val isInEgoCorridor: Boolean = true
)

data class AdasAlert(
    val type: AlertType,
    val severity: AlertSeverity,
    val message: String,
    val spokenPhrase: String? = null,
    val distanceMeters: Float? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SpeedTelemetry(
    val speedKmh: Int = 0,
    val rawSpeedMps: Float = 0f,
    val accuracyMeters: Float? = null,
    val speedAccuracyMps: Float? = null,
    val signalState: GpsSignalState = GpsSignalState.SEARCHING,
    val isSimulated: Boolean = false
)

data class DrivingSessionSummary(
    val maxSpeedKmh: Int = 0,
    val forwardCollisionAlertCount: Int = 0,
    val laneDepartureAlertCount: Int = 0
)

enum class LaneThresholdProfile(
    val displayLabel: String
) {
    STANDART("Standart"),
    PARLAMA_ISLAK("Parlama-Islak"),
    DUSUK_ISIK("Düşük Işık")
}

data class SupervisorTelemetry(
    val activeLaneProfile: LaneThresholdProfile = LaneThresholdProfile.STANDART,
    val laneAutoResetCount: Int = 0,
    val signRecoveryCount: Int = 0,
    val suppressedFalseAlarmCount: Int = 0
)

data class SupervisorDebugToast(
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class DashcamResolution(
    val displayLabel: String,
    val shortChipLabel: String,
    val quickPopoverLabel: String
) {
    HD_720P("720p (HD)", "720p", "720p"),
    FHD_1080P("1080p (Full HD)", "1080p", "1080p"),
    UHD_4K("4K (UHD)", "4K (UHD)", "4K")
}

enum class DashcamFps(
    val displayLabel: String,
    val fpsValue: Int
) {
    FPS_30("30 FPS", 30),
    FPS_60("60 FPS", 60)
}

enum class DashcamBitrateQuality(
    val displayLabel: String,
    val subLabel: String,
    val bps720p30: Int,
    val bps720p60: Int,
    val bps1080p30: Int,
    val bps1080p60: Int,
    val bps4k30: Int,
    val bps4k60: Int
) {
    ECONOMY(
        displayLabel = "Ekonomik",
        subLabel = "Düşük MB",
        bps720p30 = 5_000_000,
        bps720p60 = 8_000_000,
        bps1080p30 = 10_000_000,
        bps1080p60 = 16_000_000,
        bps4k30 = 22_000_000,
        bps4k60 = 35_000_000
    ),
    BALANCED(
        displayLabel = "Dengeli",
        subLabel = "Orta",
        bps720p30 = 8_000_000,
        bps720p60 = 12_000_000,
        bps1080p30 = 16_000_000,
        bps1080p60 = 24_000_000,
        bps4k30 = 35_000_000,
        bps4k60 = 55_000_000
    ),
    HIGH(
        displayLabel = "Yüksek",
        subLabel = "Net",
        bps720p30 = 12_000_000,
        bps720p60 = 18_000_000,
        bps1080p30 = 22_000_000,
        bps1080p60 = 32_000_000,
        bps4k30 = 50_000_000,
        bps4k60 = 75_000_000
    );

    fun resolveBitrateBps(resolution: DashcamResolution, fps: DashcamFps): Int {
        return when (resolution) {
            DashcamResolution.HD_720P -> if (fps == DashcamFps.FPS_60) bps720p60 else bps720p30
            DashcamResolution.FHD_1080P -> if (fps == DashcamFps.FPS_60) bps1080p60 else bps1080p30
            DashcamResolution.UHD_4K -> if (fps == DashcamFps.FPS_60) bps4k60 else bps4k30
        }
    }
}

enum class DashcamRecordMode(
    val displayLabel: String
) {
    MANUAL("Manuel"),
    LOOP("Döngüsel (Loop)")
}

enum class DashcamLoopDuration(
    val displayLabel: String,
    val minutes: Int,
    val durationMs: Long
) {
    MIN_1("1 dk", 1, 60_000L),
    MIN_3("3 dk", 3, 180_000L),
    MIN_5("5 dk", 5, 300_000L)
}

enum class DashcamStorageLimit(
    val displayLabel: String,
    val maxBytes: Long?
) {
    MB_500("500 MB", 500L * 1024L * 1024L),
    GB_1("1 GB", 1024L * 1024L * 1024L),
    GB_2("2 GB", 2L * 1024L * 1024L * 1024L),
    GB_4("4 GB", 4L * 1024L * 1024L * 1024L),
    GB_8("8 GB", 8L * 1024L * 1024L * 1024L),
    UNLIMITED("Sınırsız", null)
}

data class DashcamConfig(
    val resolution: DashcamResolution = DashcamResolution.FHD_1080P,
    val fps: DashcamFps = DashcamFps.FPS_30,
    val bitrateQuality: DashcamBitrateQuality = DashcamBitrateQuality.BALANCED,
    val recordMode: DashcamRecordMode = DashcamRecordMode.MANUAL,
    val loopDuration: DashcamLoopDuration = DashcamLoopDuration.MIN_3,
    val storageLimit: DashcamStorageLimit = DashcamStorageLimit.GB_2,
    val isStampEnabled: Boolean = true,
    val isAudioEnabled: Boolean = false
)

data class DashcamRecordingState(
    val isRecording: Boolean = false,
    val isBusyTransitioning: Boolean = false,
    val elapsedSeconds: Int = 0,
    val loopSegmentIndex: Int = 1,
    val activeProfileText: String? = null,
    val boundResolution: DashcamResolution? = null,
    val boundFps: DashcamFps? = null
)

data class AdasUiState(
    val inputMode: InputSourceMode = InputSourceMode.LIVE_CAMERA,
    val hasCameraPermission: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val hasAudioRecordPermission: Boolean = false,
    val hasMediaReadPermission: Boolean = false,
    val isRecordingsGalleryOpen: Boolean = false,
    val isRecordingsLoading: Boolean = false,
    val recordedVideos: List<DashcamVideoItem> = emptyList(),
    val activePlayerVideo: DashcamVideoItem? = null,
    val pendingDeleteVideo: DashcamVideoItem? = null,
    val pendingDeleteIntentSender: IntentSender? = null,
    val selectedVideoUri: Uri? = null,
    val selectedVideoName: String? = null,
    val isVideoPlaying: Boolean = true,
    val telemetry: SpeedTelemetry = SpeedTelemetry(),
    val isSimulatedSpeedEnabled: Boolean = false,
    val simulatedSpeedKmh: Int = 0,
    val isAudioMuted: Boolean = false,
    val isDebugOverlayEnabled: Boolean = false,
    val isSupervisorEnabled: Boolean = true,
    val supervisorTelemetry: SupervisorTelemetry = SupervisorTelemetry(),
    val supervisorDebugToast: SupervisorDebugToast? = null,
    val isLowLightMode: Boolean = false,
    val ambientLuma: Int = 128,
    val drivingSummary: DrivingSessionSummary = DrivingSessionSummary(),
    val dashcamConfig: DashcamConfig = DashcamConfig(),
    val dashcamRecordingState: DashcamRecordingState = DashcamRecordingState(),
    val isTestPanelExpanded: Boolean = false,
    val isModuleStatusVisible: Boolean = false,
    val analysisFps: Int = 0,
    val cameraErrorMessage: String? = null,
    val isVehicleModelLoaded: Boolean = false,
    val vehicleModelStatusMessage: String? = null,
    val detectedVehicles: List<DetectedVehicle> = emptyList(),
    val nearestVehicleDistanceMeters: Float? = null,
    val isLaneTrackingEnabled: Boolean = true,
    val isOpenCvInitialized: Boolean = false,
    val openCvStatusMessage: String? = null,
    val laneState: LaneState = LaneState(),
    val isTrafficSignEnabled: Boolean = true,
    val isTrafficSignDetectorReady: Boolean = false,
    val trafficSignStatusMessage: String? = null,
    val speedLimitState: SpeedLimitState = SpeedLimitState(),
    val sourceAspectRatio: Float = 16f / 9f,
    val videoViewportRect: NormalizedRect? = null,
    val activeAlert: AdasAlert? = null
) {
    val activeSpeedLimitKmh: Int?
        get() = if (isTrafficSignEnabled) speedLimitState.activeLimitKmh else null

    val effectiveSpeedKmh: Int
        get() = if (isSimulatedSpeedEnabled) simulatedSpeedKmh else telemetry.speedKmh

    val isSpeeding: Boolean
        get() {
            val activeSpeedLimit = activeSpeedLimitKmh
            return activeSpeedLimit != null && effectiveSpeedKmh > activeSpeedLimit
        }
}
