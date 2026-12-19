package com.adas.assistant.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.adas.assistant.camera.CameraHudPreview
import com.adas.assistant.camera.FrameConsumer
import com.adas.assistant.camera.VideoTestPlayer
import com.adas.assistant.camera.dashcam.DashcamRecorderController
import com.adas.assistant.core.model.AdasAlert
import com.adas.assistant.core.model.AdasUiState
import com.adas.assistant.core.model.AlertSeverity
import com.adas.assistant.core.model.AlertType
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.InputSourceMode
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.PreviewScaleMode
import com.adas.assistant.dashcam.DashcamMediaRepository
import com.adas.assistant.dashcam.DashcamVideoItem
import com.adas.assistant.ui.components.DASHCAM_QUICK_POPOVER_WIDTH
import com.adas.assistant.ui.components.DashcamQuickProfilePopover
import com.adas.assistant.ui.components.HudNoticeGlassCapsule
import com.adas.assistant.ui.components.ModuleStatusCard
import com.adas.assistant.ui.components.PermissionPromptOverlay
import com.adas.assistant.ui.components.SpeedLimitBadge
import com.adas.assistant.ui.components.SpeedometerGauge
import com.adas.assistant.ui.components.TopStatusBar
import com.adas.assistant.ui.components.VideoTestControls
import com.adas.assistant.ui.components.VisionOverlayCanvas
import com.adas.assistant.ui.components.WarningBanner
import com.adas.assistant.ui.recordings.RecordedVideosScreen
import com.adas.assistant.ui.theme.HudCapsuleTextShadow
import com.adas.assistant.ui.theme.HudColors
import com.adas.assistant.ui.theme.LiquidGlassButton
import com.adas.assistant.ui.theme.LiquidGlassSurface
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun HudScreen(
    uiState: AdasUiState,
    frameConsumer: FrameConsumer,
    dashcamController: DashcamRecorderController? = null,
    dashcamMediaRepository: DashcamMediaRepository? = null,
    onRequestPermissions: () -> Unit,
    onModeSelected: (InputSourceMode) -> Unit,
    onOpenRecordedVideosClick: () -> Unit = {},
    onCloseRecordedVideosClick: () -> Unit = {},
    onRefreshRecordedVideosClick: () -> Unit = {},
    onRequestMediaReadPermissionClick: () -> Unit = {},
    onWatchRecordedVideoClick: (DashcamVideoItem) -> Unit = {},
    onCloseRecordedPlayerClick: () -> Unit = {},
    onTestRecordedVideoInAdasClick: (DashcamVideoItem) -> Unit = {},
    onRequestDeleteRecordedVideoClick: (DashcamVideoItem) -> Unit = {},
    onConfirmDeleteRecordedVideoClick: (DashcamVideoItem) -> Unit = {},
    onDismissDeleteRecordedVideoClick: () -> Unit = {},
    onToggleDashcamRecord: () -> Unit = {},
    onDashcamConfigChanged: (DashcamConfig) -> Unit = {},
    onDashcamRecordingLockedNotice: () -> Unit = {},
    onDashcamAudioToggleRequested: (Boolean) -> Unit = {},
    onPickVideoClick: () -> Unit,
    onToggleVideoPlayPause: () -> Unit,
    onToggleLaneTracking: () -> Unit,
    onSetLaneTrackingEnabled: (Boolean) -> Unit,
    onRecalibrateLaneCenter: () -> Unit = {},
    onSetTrafficSignEnabled: (Boolean) -> Unit = {},
    onSimulatedSpeedToggle: (Boolean) -> Unit,
    onSimulatedSpeedChanged: (Int) -> Unit,
    onToggleAudioMute: () -> Unit,
    onSetAudioAlertsEnabled: (Boolean) -> Unit = {},
    onSetDebugOverlayEnabled: (Boolean) -> Unit = {},
    onSetSupervisorEnabled: (Boolean) -> Unit = {},
    onResetDrivingSummary: () -> Unit = {},
    onToggleModuleStatus: () -> Unit = {},
    onToggleTestPanel: () -> Unit,
    onTestAudioClick: () -> Unit,
    onClearAlert: () -> Unit,
    onClearSupervisorToast: () -> Unit = {},
    onFpsUpdated: (Int) -> Unit,
    onVideoViewportChanged: (NormalizedRect) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentView = LocalView.current
    DisposableEffect(currentView) {
        val previousKeepScreenOn = currentView.keepScreenOn
        currentView.keepScreenOn = true
        onDispose {
            currentView.keepScreenOn = previousKeepScreenOn
        }
    }

    if (uiState.isRecordingsGalleryOpen) {
        RecordedVideosScreen(
            videos = uiState.recordedVideos,
            isLoading = uiState.isRecordingsLoading,
            hasMediaReadPermission = uiState.hasMediaReadPermission,
            activePlayerVideo = uiState.activePlayerVideo,
            pendingDeleteVideo = uiState.pendingDeleteVideo,
            mediaRepository = dashcamMediaRepository,
            onBackClick = onCloseRecordedVideosClick,
            onRefreshClick = onRefreshRecordedVideosClick,
            onRequestMediaPermissionClick = onRequestMediaReadPermissionClick,
            onWatchVideoClick = onWatchRecordedVideoClick,
            onClosePlayerClick = onCloseRecordedPlayerClick,
            onTestInAdasClick = onTestRecordedVideoInAdasClick,
            onRequestDeleteVideoClick = onRequestDeleteRecordedVideoClick,
            onConfirmDeleteVideoClick = onConfirmDeleteRecordedVideoClick,
            onDismissDeleteDialogClick = onDismissDeleteRecordedVideoClick,
            modifier = modifier
        )
        return
    }

    val activeSpeedLimit = if (uiState.isTrafficSignEnabled) {
        uiState.speedLimitState.activeLimitKmh
    } else {
        null
    }
    val currentSpeedKmh = if (uiState.isSimulatedSpeedEnabled) {
        uiState.simulatedSpeedKmh
    } else {
        uiState.telemetry.speedKmh
    }
    val isSpeeding by remember(activeSpeedLimit, currentSpeedKmh) {
        derivedStateOf {
            activeSpeedLimit != null && currentSpeedKmh > activeSpeedLimit
        }
    }

    LaunchedEffect(uiState.activeAlert?.timestampMs, uiState.activeAlert?.type) {
        val alert = uiState.activeAlert
        if (alert != null && alert.type != AlertType.OVERSPEED) {
            val dismissMs = if (alert.type == AlertType.NONE) {
                NOTICE_AUTO_DISMISS_MS
            } else {
                ALERT_AUTO_DISMISS_MS
            }
            delay(dismissMs)
            onClearAlert()
        }
    }

    LaunchedEffect(
        uiState.supervisorDebugToast?.timestampMs,
        uiState.isDebugOverlayEnabled,
        uiState.isSupervisorEnabled
    ) {
        val debugToast = uiState.supervisorDebugToast
        if (debugToast != null) {
            if (!uiState.isDebugOverlayEnabled || !uiState.isSupervisorEnabled) {
                onClearSupervisorToast()
            } else {
                delay(SUPERVISOR_DEBUG_TOAST_DURATION_MS)
                onClearSupervisorToast()
            }
        }
    }

    val density = LocalDensity.current
    var isRecQuickMenuOpen by remember { mutableStateOf(false) }
    var recButtonAnchorCenterX by remember { mutableIntStateOf(0) }
    var hudOverlayRootX by remember { mutableIntStateOf(0) }
    var hudOverlayWidthPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(uiState.inputMode) {
        if (uiState.inputMode != InputSourceMode.LIVE_CAMERA) {
            isRecQuickMenuOpen = false
        }
    }

    BackHandler(enabled = isRecQuickMenuOpen) {
        isRecQuickMenuOpen = false
    }

    val isViewportActive = when (uiState.inputMode) {
        InputSourceMode.LIVE_CAMERA -> uiState.hasCameraPermission
        InputSourceMode.VIDEO_TEST -> uiState.selectedVideoUri != null
    }

    val hasAnyOverlayData = uiState.detectedVehicles.isNotEmpty() ||
        (uiState.isLaneTrackingEnabled && uiState.laneState.hasDetectedLines) ||
        (uiState.isTrafficSignEnabled && uiState.isDebugOverlayEnabled &&
            uiState.speedLimitState.debugCandidates.isNotEmpty())

    val hazeState = rememberHazeState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(HudColors.Background)
    ) {
        // 1. Blur source layer: Video / Live Camera Viewport + Computer Vision Overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState)
        ) {
            when (uiState.inputMode) {
                InputSourceMode.LIVE_CAMERA -> {
                    if (uiState.hasCameraPermission) {
                        CameraHudPreview(
                            onFpsUpdated = onFpsUpdated,
                            onCameraError = onCameraError,
                            frameConsumer = frameConsumer,
                            dashcamController = dashcamController,
                            dashcamConfig = uiState.dashcamConfig,
                            isRecordingActive = uiState.dashcamRecordingState.isRecording,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                InputSourceMode.VIDEO_TEST -> {
                    if (uiState.selectedVideoUri != null) {
                        VideoTestPlayer(
                            videoUri = uiState.selectedVideoUri,
                            isPlaying = uiState.isVideoPlaying,
                            onFpsUpdated = onFpsUpdated,
                            onVideoViewportChanged = onVideoViewportChanged,
                            frameConsumer = frameConsumer,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            if (isViewportActive && hasAnyOverlayData) {
                val scaleMode = if (uiState.inputMode == InputSourceMode.LIVE_CAMERA) {
                    PreviewScaleMode.FILL_CENTER
                } else {
                    PreviewScaleMode.FIT_CENTER
                }
                VisionOverlayCanvas(
                    vehicles = uiState.detectedVehicles,
                    laneState = uiState.laneState,
                    isLaneTrackingEnabled = uiState.isLaneTrackingEnabled,
                    isDebugOverlayEnabled = uiState.isDebugOverlayEnabled,
                    signCandidates = if (uiState.isTrafficSignEnabled && uiState.isDebugOverlayEnabled) {
                        uiState.speedLimitState.debugCandidates
                    } else {
                        emptyList()
                    },
                    sourceAspectRatio = uiState.sourceAspectRatio,
                    scaleMode = scaleMode,
                    videoViewportRect = if (uiState.inputMode == InputSourceMode.VIDEO_TEST) {
                        uiState.videoViewportRect
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 2. Empty / Permission prompt overlays (siblings of hazeSource, below TopStatusBar)
        if (uiState.inputMode == InputSourceMode.LIVE_CAMERA && !uiState.hasCameraPermission) {
            PermissionPromptOverlay(
                hazeState = hazeState,
                onGrantPermissionsClick = onRequestPermissions,
                onSwitchToVideoModeClick = { onModeSelected(InputSourceMode.VIDEO_TEST) }
            )
        } else if (uiState.inputMode == InputSourceMode.VIDEO_TEST && uiState.selectedVideoUri == null) {
            VideoEmptyStateOverlay(
                hazeState = hazeState,
                onPickVideoClick = onPickVideoClick
            )
        }

        // 3. HUD Telemetry & Liquid Glass Controls Layer
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .onGloballyPositioned { coords ->
                    hudOverlayRootX = coords.positionInRoot().x.roundToInt()
                    hudOverlayWidthPx = coords.size.width
                }
        ) {
            TopStatusBar(
                inputMode = uiState.inputMode,
                gpsSignalState = uiState.telemetry.signalState,
                analysisFps = uiState.analysisFps,
                dashcamConfig = uiState.dashcamConfig,
                dashcamRecordingState = uiState.dashcamRecordingState,
                isRecQuickMenuOpen = isRecQuickMenuOpen,
                isAudioMuted = uiState.isAudioMuted,
                isTestPanelExpanded = uiState.isTestPanelExpanded,
                isModuleStatusVisible = uiState.isModuleStatusVisible,
                hazeState = hazeState,
                onModeSelected = onModeSelected,
                onToggleDashcamRecord = {
                    if (isRecQuickMenuOpen) {
                        isRecQuickMenuOpen = false
                    }
                    onToggleDashcamRecord()
                },
                onToggleRecQuickMenu = {
                    isRecQuickMenuOpen = !isRecQuickMenuOpen
                },
                onRecButtonPositioned = { centerRootX ->
                    recButtonAnchorCenterX = centerRootX
                },
                onDashcamConfigChanged = onDashcamConfigChanged,
                onDashcamRecordingLockedNotice = onDashcamRecordingLockedNotice,
                onToggleMute = onToggleAudioMute,
                onToggleModuleStatus = onToggleModuleStatus,
                onToggleTestPanel = {
                    if (isRecQuickMenuOpen) {
                        isRecQuickMenuOpen = false
                    }
                    onToggleTestPanel()
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )

            val bannerEndPadding = if (uiState.isTestPanelExpanded) 356.dp else 0.dp
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 50.dp, end = bannerEndPadding),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val nonOverspeedAlert = uiState.activeAlert?.takeIf {
                    it.type != AlertType.OVERSPEED
                }
                val liveOverspeedAlert = if (isSpeeding && activeSpeedLimit != null) {
                    AdasAlert(
                        type = AlertType.OVERSPEED,
                        severity = AlertSeverity.WARNING,
                        message = "HIZ SINIRI AŞILDI ($currentSpeedKmh / $activeSpeedLimit km/s)"
                    )
                } else {
                    null
                }
                val activeDrivingAlert = when {
                    nonOverspeedAlert != null && nonOverspeedAlert.type != AlertType.NONE -> nonOverspeedAlert
                    liveOverspeedAlert != null -> liveOverspeedAlert
                    else -> null
                }
                val activeNoticeAlert = nonOverspeedAlert?.takeIf {
                    it.type == AlertType.NONE && activeDrivingAlert == null
                }
                var cachedNoticeAlert by remember { mutableStateOf<AdasAlert?>(null) }
                if (activeNoticeAlert != null) {
                    cachedNoticeAlert = activeNoticeAlert
                }

                if (activeDrivingAlert != null) {
                    WarningBanner(
                        alert = activeDrivingAlert,
                        hazeState = hazeState
                    )
                }

                AnimatedVisibility(
                    visible = activeNoticeAlert != null,
                    enter = fadeIn(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ) + slideInVertically(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        initialOffsetY = { fullHeight -> -fullHeight / 2 }
                    ),
                    exit = fadeOut(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ) + slideOutVertically(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                        targetOffsetY = { fullHeight -> -fullHeight / 2 }
                    )
                ) {
                    val noticeToShow = activeNoticeAlert ?: cachedNoticeAlert
                    if (noticeToShow != null) {
                        HudNoticeGlassCapsule(
                            alert = noticeToShow,
                            hazeState = hazeState
                        )
                    }
                }

                // Developer / Debug-only Self-Healing Supervisor toast pill (auto-fades after 1.5 s)
                val visibleDebugToast = uiState.supervisorDebugToast?.takeIf {
                    uiState.isDebugOverlayEnabled && uiState.isSupervisorEnabled
                }
                var cachedDebugToastText by remember { mutableStateOf<String?>(null) }
                if (visibleDebugToast != null) {
                    cachedDebugToastText = visibleDebugToast.message
                }

                AnimatedVisibility(
                    visible = visibleDebugToast != null,
                    enter = fadeIn(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ) + slideInVertically(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                        initialOffsetY = { fullHeight -> -fullHeight / 2 }
                    ),
                    exit = fadeOut(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ) + slideOutVertically(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                        targetOffsetY = { fullHeight -> -fullHeight / 2 }
                    )
                ) {
                    val pillText = visibleDebugToast?.message ?: cachedDebugToastText
                    if (!pillText.isNullOrEmpty()) {
                        SupervisorDebugGlassPill(
                            message = pillText,
                            hazeState = hazeState
                        )
                    }
                }

                if (!uiState.isVehicleModelLoaded && uiState.vehicleModelStatusMessage != null) {
                    LiquidGlassSurface(
                        hazeState = hazeState,
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = HudColors.AmberWarn.copy(alpha = 0.20f),
                        fallbackBackgroundColor = Color(0xA6362506),
                        borderTint = HudColors.AmberWarn,
                        borderStartAlpha = 0.56f,
                        borderEndAlpha = 0.20f
                    ) {
                        Text(
                            text = uiState.vehicleModelStatusMessage,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                if (!uiState.isOpenCvInitialized && uiState.openCvStatusMessage != null) {
                    LiquidGlassSurface(
                        hazeState = hazeState,
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = HudColors.AmberWarn.copy(alpha = 0.20f),
                        fallbackBackgroundColor = Color(0xA6362506),
                        borderTint = HudColors.AmberWarn,
                        borderStartAlpha = 0.56f,
                        borderEndAlpha = 0.20f
                    ) {
                        Text(
                            text = uiState.openCvStatusMessage,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }

                if (uiState.cameraErrorMessage != null && uiState.inputMode == InputSourceMode.LIVE_CAMERA) {
                    LiquidGlassSurface(
                        hazeState = hazeState,
                        shape = RoundedCornerShape(16.dp),
                        blurRadius = 20.dp,
                        tintColor = Color(0x884A0D1C),
                        fallbackBackgroundColor = Color(0xBE380915),
                        borderTint = Color(0xFFE7A9B8),
                        borderStartAlpha = 0.42f,
                        borderEndAlpha = 0.14f
                    ) {
                        Text(
                            text = uiState.cameraErrorMessage,
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Bottom-Left: Frosted glass speedometer numerals + optional location permission prompt
            Column(
                modifier = Modifier.align(Alignment.BottomStart),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (uiState.inputMode == InputSourceMode.LIVE_CAMERA &&
                    uiState.hasCameraPermission &&
                    !uiState.hasLocationPermission &&
                    !uiState.isSimulatedSpeedEnabled
                ) {
                    LiquidGlassButton(
                        hazeState = hazeState,
                        onClick = onRequestPermissions,
                        accentColor = HudColors.AmberWarn,
                        isAccentFilled = true
                    ) {
                        Text(
                            text = "GPS Hız İçin Konum İzni Ver",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                var lastNonNullSignState by remember { mutableStateOf(uiState.speedLimitState) }
                if (uiState.speedLimitState.activeLimitKmh != null) {
                    lastNonNullSignState = uiState.speedLimitState
                }
                val showSpeedSignBadge = uiState.isTrafficSignEnabled &&
                    uiState.speedLimitState.activeLimitKmh != null

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    SpeedometerGauge(
                        telemetry = uiState.telemetry,
                        hazeState = hazeState
                    )

                    AnimatedVisibility(
                        visible = showSpeedSignBadge,
                        enter = fadeIn() + scaleIn(initialScale = 0.88f),
                        exit = fadeOut() + scaleOut(targetScale = 0.88f)
                    ) {
                        SpeedLimitBadge(
                            speedLimitState = if (showSpeedSignBadge) {
                                uiState.speedLimitState
                            } else {
                                lastNonNullSignState.copy(isOverspeeding = false)
                            },
                            isSpeeding = showSpeedSignBadge && isSpeeding,
                            hazeState = hazeState
                        )
                    }
                }
            }

            // Bottom-Right: Hidden by default so driving view & signs stay unobstructed;
            // shows Settings drawer when opened, or compact Module Status card only when (i) info button is toggled on.
            val nearestEgoZone = uiState.detectedVehicles
                .filter { it.isInEgoCorridor }
                .minByOrNull { it.distanceMeters }
                ?.zone

            if (uiState.isTestPanelExpanded) {
                VideoTestControls(
                    inputMode = uiState.inputMode,
                    selectedVideoName = uiState.selectedVideoName,
                    hasVideoSelected = uiState.selectedVideoUri != null,
                    isVideoPlaying = uiState.isVideoPlaying,
                    isLaneTrackingEnabled = uiState.isLaneTrackingEnabled,
                    calibratedCenterX = uiState.laneState.calibratedCenterX,
                    isTrafficSignEnabled = uiState.isTrafficSignEnabled,
                    activeSpeedLimitKmh = uiState.activeSpeedLimitKmh,
                    isSimulatedSpeedEnabled = uiState.isSimulatedSpeedEnabled,
                    simulatedSpeedKmh = uiState.simulatedSpeedKmh,
                    isAudioAlertsEnabled = !uiState.isAudioMuted,
                    isDebugOverlayEnabled = uiState.isDebugOverlayEnabled,
                    isSupervisorEnabled = uiState.isSupervisorEnabled,
                    supervisorTelemetry = uiState.supervisorTelemetry,
                    isLowLightMode = uiState.isLowLightMode,
                    ambientLuma = uiState.ambientLuma,
                    drivingSummary = uiState.drivingSummary,
                    dashcamConfig = uiState.dashcamConfig,
                    dashcamRecordingState = uiState.dashcamRecordingState,
                    isVehicleModelLoaded = uiState.isVehicleModelLoaded,
                    nearestVehicleDistanceMeters = uiState.nearestVehicleDistanceMeters,
                    isOpenCvInitialized = uiState.isOpenCvInitialized,
                    isLaneDeparting = uiState.laneState.isAnyDeparting,
                    isTrafficSignDetectorReady = uiState.isTrafficSignDetectorReady,
                    isOverspeeding = isSpeeding,
                    hazeState = hazeState,
                    onModeSelected = onModeSelected,
                    onOpenRecordedVideosClick = onOpenRecordedVideosClick,
                    onPickVideoClick = onPickVideoClick,
                    onToggleVideoPlayPause = onToggleVideoPlayPause,
                    onLaneTrackingToggle = onSetLaneTrackingEnabled,
                    onRecalibrateLaneCenterClick = onRecalibrateLaneCenter,
                    onTrafficSignToggle = onSetTrafficSignEnabled,
                    onAudioAlertsToggle = onSetAudioAlertsEnabled,
                    onDebugOverlayToggle = onSetDebugOverlayEnabled,
                    onSupervisorToggle = onSetSupervisorEnabled,
                    onSimulatedSpeedToggle = onSimulatedSpeedToggle,
                    onSimulatedSpeedChanged = onSimulatedSpeedChanged,
                    onDashcamConfigChanged = onDashcamConfigChanged,
                    onDashcamAudioToggleRequested = onDashcamAudioToggleRequested,
                    onResetDrivingSummaryClick = onResetDrivingSummary,
                    onTestAudioClick = onTestAudioClick,
                    onCloseClick = onToggleTestPanel,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(top = 56.dp)
                )
            } else if (uiState.isModuleStatusVisible) {
                ModuleStatusCard(
                    isVehicleModelLoaded = uiState.isVehicleModelLoaded,
                    nearestVehicleDistanceMeters = uiState.nearestVehicleDistanceMeters,
                    nearestVehicleZone = nearestEgoZone,
                    isLowLightMode = uiState.isLowLightMode,
                    isLaneTrackingEnabled = uiState.isLaneTrackingEnabled,
                    isOpenCvInitialized = uiState.isOpenCvInitialized,
                    isLaneDeparting = uiState.laneState.isAnyDeparting,
                    isTrafficSignEnabled = uiState.isTrafficSignEnabled,
                    isTrafficSignDetectorReady = uiState.isTrafficSignDetectorReady,
                    activeSpeedLimitKmh = activeSpeedLimit,
                    isOverspeeding = isSpeeding,
                    isSupervisorEnabled = uiState.isSupervisorEnabled,
                    supervisorTelemetry = uiState.supervisorTelemetry,
                    hazeState = hazeState,
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }

            // In-window REC Long-Press Quick Resolution & FPS Liquid Glass Popover
            val showRecPopover = isRecQuickMenuOpen && uiState.inputMode == InputSourceMode.LIVE_CAMERA
            if (showRecPopover) {
                val dismissInteractionSource = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = dismissInteractionSource,
                            indication = null,
                            onClick = { isRecQuickMenuOpen = false }
                        )
                )
            }

            val popoverWidthPx = with(density) { DASHCAM_QUICK_POPOVER_WIDTH.roundToPx() }
            val popoverTopOffsetPx = with(density) { 44.dp.roundToPx() }
            val popoverLocalX = if (hudOverlayWidthPx > popoverWidthPx && recButtonAnchorCenterX > 0) {
                (recButtonAnchorCenterX - hudOverlayRootX - popoverWidthPx / 2)
                    .coerceIn(0, hudOverlayWidthPx - popoverWidthPx)
            } else {
                (hudOverlayWidthPx - popoverWidthPx).coerceAtLeast(0)
            }

            AnimatedVisibility(
                visible = showRecPopover,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(x = popoverLocalX, y = popoverTopOffsetPx) },
                enter = fadeIn(
                    animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing)
                ) + scaleIn(
                    animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
                    initialScale = 0.94f,
                    transformOrigin = TransformOrigin(0.5f, 0f)
                ),
                exit = fadeOut(
                    animationSpec = tween(durationMillis = 130, easing = FastOutSlowInEasing)
                ) + scaleOut(
                    animationSpec = tween(durationMillis = 130, easing = FastOutSlowInEasing),
                    targetScale = 0.94f,
                    transformOrigin = TransformOrigin(0.5f, 0f)
                )
            ) {
                val isRecordingLocked = uiState.dashcamRecordingState.isRecording
                DashcamQuickProfilePopover(
                    config = uiState.dashcamConfig,
                    isRecordingLocked = isRecordingLocked,
                    hazeState = hazeState,
                    onSelectResolution = { res ->
                        if (isRecordingLocked) {
                            onDashcamRecordingLockedNotice()
                        } else if (uiState.dashcamConfig.resolution != res) {
                            onDashcamConfigChanged(uiState.dashcamConfig.copy(resolution = res))
                        }
                    },
                    onSelectFps = { fps ->
                        if (isRecordingLocked) {
                            onDashcamRecordingLockedNotice()
                        } else if (uiState.dashcamConfig.fps != fps) {
                            onDashcamConfigChanged(uiState.dashcamConfig.copy(fps = fps))
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun VideoEmptyStateOverlay(
    hazeState: HazeState,
    onPickVideoClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        LiquidGlassSurface(
            hazeState = hazeState,
            shape = RoundedCornerShape(26.dp),
            blurRadius = 26.dp,
            tintColor = Color(0x360C1422),
            fallbackBackgroundColor = Color(0xB80A1220),
            borderStartAlpha = 0.46f,
            borderEndAlpha = 0.14f
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = HudColors.CyanAccent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Dashcam Test Videosu Seçilmedi",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "Galeriden bir .mp4 sürüş videosu seçerek HUD ve test hızı slider'ını deneyebilirsiniz.",
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 13.sp
                )

                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    HudColors.CyanAccent.copy(alpha = 0.36f),
                                    HudColors.CyanAccent.copy(alpha = 0.18f)
                                )
                            )
                        )
                        .border(1.dp, HudColors.CyanAccent.copy(alpha = 0.65f), RoundedCornerShape(50))
                        .clickable(role = Role.Button, onClick = onPickVideoClick)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Galeriden .mp4 Seç",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SupervisorDebugGlassPill(
    message: String,
    hazeState: HazeState,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .hazeEffect(
                state = hazeState,
                style = HazeStyle(
                    backgroundColor = Color.Black.copy(alpha = 0.52f),
                    blurRadius = 18.dp,
                    noiseFactor = 0.03f,
                    tint = HazeTint(Color.White.copy(alpha = 0.05f))
                )
            )
            .background(Color.Black.copy(alpha = 0.50f))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        Color.Transparent
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = message,
            style = TextStyle(
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                shadow = HudCapsuleTextShadow
            ),
            maxLines = 1,
            softWrap = false
        )
    }
}

private const val ALERT_AUTO_DISMISS_MS = 900L
private const val NOTICE_AUTO_DISMISS_MS = 2_100L
private const val SUPERVISOR_DEBUG_TOAST_DURATION_MS = 1_500L
