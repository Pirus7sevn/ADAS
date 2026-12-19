package com.adas.assistant.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.adas.assistant.camera.FrameConsumer
import com.adas.assistant.camera.dashcam.DashcamRecorderController
import com.adas.assistant.core.audio.AlertSoundManager
import com.adas.assistant.core.model.AdasAlert
import com.adas.assistant.core.model.AdasUiState
import com.adas.assistant.core.model.AlertSeverity
import com.adas.assistant.core.model.AlertType
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamRecordingState
import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.DrivingSessionSummary
import com.adas.assistant.core.model.GpsSignalState
import com.adas.assistant.core.model.InputSourceMode
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.SpeedLimitState
import com.adas.assistant.core.model.SpeedTelemetry
import com.adas.assistant.core.model.SupervisorDebugToast
import com.adas.assistant.core.model.SupervisorTelemetry
import com.adas.assistant.core.preferences.AdasSettingsStore
import com.adas.assistant.core.preferences.PersistedAdasSettings
import com.adas.assistant.dashcam.DashcamMediaRepository
import com.adas.assistant.dashcam.DashcamVideoItem
import com.adas.assistant.dashcam.DeleteVideoResult
import com.adas.assistant.location.SpeedLocationTracker
import com.adas.assistant.supervisor.AdasSupervisor
import com.adas.assistant.vision.VisionFrameResult
import com.adas.assistant.vision.VisionPipelineCoordinator
import com.adas.assistant.vision.lane.LaneDetector
import com.adas.assistant.vision.sign.SpeedSignDetector
import com.adas.assistant.vision.vehicle.DistanceEstimator
import com.adas.assistant.vision.vehicle.EgoCorridorEvaluator
import com.adas.assistant.vision.vehicle.VehicleDetector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

@OptIn(ExperimentalCoroutinesApi::class)
class AdasViewModel(
    private val locationTracker: SpeedLocationTracker,
    private val soundManager: AlertSoundManager,
    vehicleDetector: VehicleDetector,
    laneDetector: LaneDetector,
    speedSignDetector: SpeedSignDetector = SpeedSignDetector(),
    private val settingsStore: AdasSettingsStore? = null,
    appContext: Context? = null
) : ViewModel() {

    private val initialSettings: PersistedAdasSettings =
        settingsStore?.loadSettings() ?: PersistedAdasSettings()

    private val _uiState: MutableStateFlow<AdasUiState> = MutableStateFlow(
        AdasUiState(
            isAudioMuted = !initialSettings.isAudioAlertsEnabled,
            isDebugOverlayEnabled = initialSettings.isDebugOverlayEnabled,
            isSupervisorEnabled = initialSettings.isSupervisorEnabled,
            supervisorTelemetry = SupervisorTelemetry(),
            dashcamConfig = initialSettings.dashcamConfig,
            isVehicleModelLoaded = vehicleDetector.isModelAvailable,
            vehicleModelStatusMessage = vehicleDetector.statusMessage,
            isLaneTrackingEnabled = initialSettings.isLaneTrackingEnabled,
            isOpenCvInitialized = laneDetector.isInitialized,
            openCvStatusMessage = laneDetector.statusMessage,
            laneState = LaneState(calibratedCenterX = initialSettings.calibratedLaneCenterX),
            isTrafficSignEnabled = initialSettings.isTrafficSignEnabled,
            isTrafficSignDetectorReady = speedSignDetector.isReady,
            trafficSignStatusMessage = speedSignDetector.statusMessage
        )
    )
    val uiState: StateFlow<AdasUiState> = _uiState.asStateFlow()

    private val adasSupervisor: AdasSupervisor = AdasSupervisor(
        initialEnabled = initialSettings.isSupervisorEnabled,
        currentSpeedProvider = { _uiState.value.effectiveSpeedKmh },
        onDebugToast = ::onSupervisorDebugToast
    )

    val dashcamController: DashcamRecorderController? = appContext?.applicationContext?.let { ctx ->
        DashcamRecorderController(
            context = ctx,
            scope = viewModelScope,
            speedKmhProvider = { _uiState.value.effectiveSpeedKmh },
            onStateChanged = ::onDashcamRecordingStateChanged,
            onInfoNotice = ::showDashcamNotice
        )
    }

    val dashcamMediaRepository: DashcamMediaRepository? = appContext?.applicationContext?.let { ctx ->
        DashcamMediaRepository(ctx)
    }

    private val visionCoordinator: VisionPipelineCoordinator = VisionPipelineCoordinator(
        vehicleDetector = vehicleDetector,
        laneDetector = laneDetector,
        speedSignDetector = speedSignDetector,
        supervisor = adasSupervisor,
        onResult = ::onVisionResult
    )

    val frameConsumer: FrameConsumer = visionCoordinator

    private val locationPermissionFlow: MutableStateFlow<Boolean> = MutableStateFlow(false)
    private val simulatedModeFlow: MutableStateFlow<Boolean> = MutableStateFlow(false)

    @Volatile
    private var activeOverspeedLimitTracked: Int? = null

    @Volatile
    private var belowSpeedLimitSinceMs: Long = 0L

    @Volatile
    private var wasOverspeedingState: Boolean = false

    @Volatile
    private var lastPersistedCenterX: Float = initialSettings.calibratedLaneCenterX

    @Volatile
    private var lastCenterPersistTimestampMs: Long = 0L

    @Volatile
    private var lastObservedVehicleSeq: Long = 0L

    @Volatile
    private var awaitingScopedDeleteVideo: DashcamVideoItem? = null

    private val summaryLock = Any()
    private var isFcwEpisodeActive: Boolean = false
    private var fcwClearSinceMs: Long = -1L
    private var lastFcwCountedMs: Long = -10_000L

    private var isLdwEpisodeActive: Boolean = false
    private var lastLdwCountedMs: Long = -10_000L

    init {
        _uiState.update { state ->
            state.copy(supervisorTelemetry = adasSupervisor.telemetrySnapshot())
        }
        visionCoordinator.setLaneTrackingEnabled(initialSettings.isLaneTrackingEnabled)
        visionCoordinator.setTrafficSignEnabled(initialSettings.isTrafficSignEnabled)
        visionCoordinator.restoreLaneCenterCalibration(
            centerX = initialSettings.calibratedLaneCenterX,
            hasSavedCalibration = initialSettings.hasSavedLaneCalibration
        )
        observeTelemetry()
        observeSustainedOverspeedAudio()
    }

    private fun observeTelemetry() {
        viewModelScope.launch {
            combine(locationPermissionFlow, simulatedModeFlow) { hasPermission, isSimulated ->
                hasPermission to isSimulated
            }
                .distinctUntilChanged()
                .flatMapLatest { (hasPermission, isSimulated) ->
                    if (isSimulated) {
                        flowOf(null)
                    } else if (!hasPermission) {
                        flowOf(SpeedTelemetry(signalState = GpsSignalState.PERMISSION_MISSING))
                    } else {
                        locationTracker.observeSpeed()
                    }
                }
                .collect { gpsTelemetry ->
                    if (gpsTelemetry != null) {
                        var pendingSoundAlert: AdasAlert? = null
                        var suppressAutoAudioSnapshot = false
                        _uiState.update { state ->
                            if (state.isSimulatedSpeedEnabled || state.isRecordingsGalleryOpen) {
                                state
                            } else {
                                suppressAutoAudioSnapshot = state.isAudioMuted ||
                                    state.isTestPanelExpanded ||
                                    state.isRecordingsGalleryOpen
                                val reconciled = applySpeedAndOverspeedToState(
                                    state = state.copy(telemetry = gpsTelemetry),
                                    nowMs = System.currentTimeMillis()
                                )
                                pendingSoundAlert = reconciled.second
                                reconciled.first
                            }
                        }
                        pendingSoundAlert?.let { soundManager.triggerAlert(it, suppressAutoAudioSnapshot) }
                    }
                }
        }
    }

    /**
     * Ensures sustained overspeeding repeats its soft warning beep at most once every 6 seconds
     * even when GPS emissions are steady on cruise control or video playback is paused.
     */
    private fun observeSustainedOverspeedAudio() {
        viewModelScope.launch {
            while (isActive) {
                delay(1_000L)
                val snap = _uiState.value
                val limit = snap.activeSpeedLimitKmh
                if (snap.isSpeeding &&
                    limit != null &&
                    !snap.isAudioMuted &&
                    !snap.isTestPanelExpanded &&
                    !snap.isRecordingsGalleryOpen
                ) {
                    val alert = buildOverspeedAlert(
                        speedKmh = snap.effectiveSpeedKmh,
                        limitKmh = limit,
                        timestampMs = System.currentTimeMillis()
                    )
                    soundManager.triggerAlert(alert, isMuted = false)
                }
            }
        }
    }

    private fun evaluateOverspeedAudioEdge(
        isSpeeding: Boolean,
        activeSpeedLimit: Int?,
        overspeedAlert: AdasAlert?,
        nowMs: Long
    ): AdasAlert? {
        if (isSpeeding && activeSpeedLimit != null && overspeedAlert != null) {
            val limitChanged = activeOverspeedLimitTracked != null &&
                activeOverspeedLimitTracked != activeSpeedLimit
            val recoveredCleanlyBefore = !wasOverspeedingState &&
                (belowSpeedLimitSinceMs <= 0L || (nowMs - belowSpeedLimitSinceMs) >= OVERSPEED_REARM_BELOW_MS)
            if (limitChanged || recoveredCleanlyBefore) {
                soundManager.resetOverspeedCooldown()
            }
            activeOverspeedLimitTracked = activeSpeedLimit
            wasOverspeedingState = true
            belowSpeedLimitSinceMs = -1L
            return overspeedAlert
        } else {
            if (wasOverspeedingState) {
                wasOverspeedingState = false
                belowSpeedLimitSinceMs = nowMs
            } else if (belowSpeedLimitSinceMs > 0L && (nowMs - belowSpeedLimitSinceMs) >= OVERSPEED_REARM_BELOW_MS) {
                soundManager.resetOverspeedCooldown()
                belowSpeedLimitSinceMs = 0L
                activeOverspeedLimitTracked = null
            }
            return null
        }
    }

    private fun computeEpisodeIncrements(
        isCollisionDanger: Boolean,
        isLaneDeparting: Boolean,
        nowMs: Long
    ): Pair<Int, Int> {
        var fcwAdd = 0
        var ldwAdd = 0
        synchronized(summaryLock) {
            if (isCollisionDanger) {
                fcwClearSinceMs = -1L
                if (!isFcwEpisodeActive && (nowMs - lastFcwCountedMs) >= FCW_EPISODE_DEBOUNCE_MS) {
                    isFcwEpisodeActive = true
                    lastFcwCountedMs = nowMs
                    fcwAdd = 1
                }
            } else if (isFcwEpisodeActive) {
                if (fcwClearSinceMs < 0L) {
                    fcwClearSinceMs = nowMs
                } else if ((nowMs - fcwClearSinceMs) >= FCW_EPISODE_CLEAR_MS) {
                    isFcwEpisodeActive = false
                    fcwClearSinceMs = -1L
                }
            }

            if (isLaneDeparting) {
                if (!isLdwEpisodeActive && (nowMs - lastLdwCountedMs) >= LDW_EPISODE_DEBOUNCE_MS) {
                    isLdwEpisodeActive = true
                    lastLdwCountedMs = nowMs
                    ldwAdd = 1
                }
            } else {
                isLdwEpisodeActive = false
            }
        }
        return fcwAdd to ldwAdd
    }

    private fun maybePersistCalibratedLaneCenter(centerX: Float, nowMs: Long) {
        val store = settingsStore ?: return
        if (abs(centerX - lastPersistedCenterX) >= 0.008f &&
            (nowMs - lastCenterPersistTimestampMs) >= 2_500L
        ) {
            lastPersistedCenterX = centerX
            lastCenterPersistTimestampMs = nowMs
            store.saveCalibratedLaneCenter(centerX, hasSavedCalibration = true)
        }
    }

    private fun classifyVehiclesForSpeed(
        rawVehicles: List<DetectedVehicle>,
        laneState: LaneState,
        speedKmh: Int
    ): List<DetectedVehicle> {
        if (rawVehicles.isEmpty()) return emptyList()
        val dynamicallyZoned = rawVehicles.map { vehicle ->
            vehicle.copy(
                zone = DistanceEstimator.classifyDynamicZone(
                    distanceMeters = vehicle.distanceMeters,
                    speedKmh = speedKmh
                )
            )
        }
        return EgoCorridorEvaluator.applyCorridorClassification(
            vehicles = dynamicallyZoned,
            laneState = laneState
        )
    }

    private fun onVisionResult(result: VisionFrameResult) {
        val snapshotState = _uiState.value
        if (snapshotState.isRecordingsGalleryOpen) {
            return
        }
        if (result.vehicleInferenceSeq > 0L) {
            lastObservedVehicleSeq = result.vehicleInferenceSeq
        }
        val currentSpeedSnapshot = snapshotState.effectiveSpeedKmh
        val effectiveLaneSnapshot = if (snapshotState.isLaneTrackingEnabled) {
            result.laneState
        } else {
            LaneState()
        }

        val rawClassifiedVehicles = classifyVehiclesForSpeed(
            rawVehicles = result.vehicles,
            laneState = effectiveLaneSnapshot,
            speedKmh = currentSpeedSnapshot
        )
        val distanceOutcome = adasSupervisor.superviseLeadDistance(
            classifiedVehicles = rawClassifiedVehicles,
            speedKmh = currentSpeedSnapshot,
            vehicleInferenceSeq = result.vehicleInferenceSeq,
            timestampMs = result.timestampMs
        )
        val classifiedVehicles = distanceOutcome.sanitizedVehicles
        val nearestEgoVehicle = distanceOutcome.nearestEgoVehicle
        val isCollisionDanger = distanceOutcome.isFcwDangerConfirmed
        val latestSupervisorTelemetry = adasSupervisor.telemetrySnapshot()

        val laneAlert = when {
            effectiveLaneSnapshot.isLeftDeparting -> AdasAlert(
                type = AlertType.LANE_DEPARTURE_LEFT,
                severity = AlertSeverity.CRITICAL,
                message = "ŞERİT İHLALİ (SOL)",
                spokenPhrase = "Şerit ihlali",
                timestampMs = result.timestampMs
            )
            effectiveLaneSnapshot.isRightDeparting -> AdasAlert(
                type = AlertType.LANE_DEPARTURE_RIGHT,
                severity = AlertSeverity.CRITICAL,
                message = "ŞERİT İHLALİ (SAĞ)",
                spokenPhrase = "Şerit ihlali",
                timestampMs = result.timestampMs
            )
            else -> null
        }

        val collisionAlert = if (isCollisionDanger && nearestEgoVehicle != null) {
            buildCollisionAlert(nearestEgoVehicle.distanceMeters, result.timestampMs)
        } else {
            null
        }

        val (fcwIncrement, ldwIncrement) = computeEpisodeIncrements(
            isCollisionDanger = isCollisionDanger,
            isLaneDeparting = effectiveLaneSnapshot.isAnyDeparting,
            nowMs = result.timestampMs
        )
        if (snapshotState.isLaneTrackingEnabled && effectiveLaneSnapshot.hasDetectedLines) {
            maybePersistCalibratedLaneCenter(
                centerX = effectiveLaneSnapshot.calibratedCenterX,
                nowMs = result.timestampMs
            )
        }

        var overspeedAudioCandidate: AdasAlert? = null

        _uiState.update { state ->
            val rawSignState = if (state.isTrafficSignEnabled) {
                result.speedLimitState
            } else {
                SpeedLimitState()
            }
            val currentSpeedKmh = state.effectiveSpeedKmh
            val activeSpeedLimit = if (state.isTrafficSignEnabled) rawSignState.activeLimitKmh else null
            val isSpeeding = activeSpeedLimit != null && currentSpeedKmh > activeSpeedLimit

            val effectiveSignState = rawSignState.copy(isOverspeeding = isSpeeding)
            val overspeedAlert = if (isSpeeding && activeSpeedLimit != null) {
                buildOverspeedAlert(currentSpeedKmh, activeSpeedLimit, result.timestampMs)
            } else {
                null
            }

            overspeedAudioCandidate = evaluateOverspeedAudioEdge(
                isSpeeding = isSpeeding,
                activeSpeedLimit = activeSpeedLimit,
                overspeedAlert = overspeedAlert,
                nowMs = result.timestampMs
            )

            val priorityAlert = laneAlert ?: collisionAlert ?: overspeedAlert
            val keepInfoAlert = state.activeAlert?.type == AlertType.NONE
            val updatedAlert = when {
                priorityAlert != null -> priorityAlert
                keepInfoAlert -> state.activeAlert
                else -> null
            }

            val recordableSpeed = if (state.isSimulatedSpeedEnabled ||
                state.telemetry.signalState == GpsSignalState.ACTIVE
            ) {
                currentSpeedKmh
            } else {
                0
            }
            val nextSummary = state.drivingSummary.copy(
                maxSpeedKmh = max(state.drivingSummary.maxSpeedKmh, recordableSpeed),
                forwardCollisionAlertCount = state.drivingSummary.forwardCollisionAlertCount + fcwIncrement,
                laneDepartureAlertCount = state.drivingSummary.laneDepartureAlertCount + ldwIncrement
            )

            state.copy(
                detectedVehicles = classifiedVehicles,
                nearestVehicleDistanceMeters = nearestEgoVehicle?.distanceMeters,
                laneState = if (state.isLaneTrackingEnabled) effectiveLaneSnapshot else state.laneState.copy(
                    leftLine = null,
                    rightLine = null,
                    isLeftDeparting = false,
                    isRightDeparting = false
                ),
                speedLimitState = effectiveSignState,
                supervisorTelemetry = latestSupervisorTelemetry,
                isLowLightMode = result.isLowLightMode,
                ambientLuma = result.ambientLuma,
                drivingSummary = nextSummary,
                sourceAspectRatio = result.sourceAspectRatio,
                activeAlert = updatedAlert
            )
        }

        if (!isCollisionDanger) {
            soundManager.onCollisionDangerCleared()
        }

        val currentStateAfterUpdate = _uiState.value
        val suppressAutoAudio = currentStateAfterUpdate.isAudioMuted ||
            currentStateAfterUpdate.isTestPanelExpanded ||
            currentStateAfterUpdate.isRecordingsGalleryOpen
        when {
            collisionAlert != null -> soundManager.triggerAlert(collisionAlert, suppressAutoAudio)
            laneAlert != null -> soundManager.triggerAlert(laneAlert, suppressAutoAudio)
            overspeedAudioCandidate != null -> {
                soundManager.triggerAlert(overspeedAudioCandidate!!, suppressAutoAudio)
            }
        }
    }

    private fun applySpeedAndOverspeedToState(
        state: AdasUiState,
        nowMs: Long
    ): Pair<AdasUiState, AdasAlert?> {
        val currentSpeed = state.effectiveSpeedKmh
        val rawReZonedVehicles = classifyVehiclesForSpeed(
            rawVehicles = state.detectedVehicles,
            laneState = state.laneState,
            speedKmh = currentSpeed
        )
        val distanceOutcome = adasSupervisor.superviseLeadDistance(
            classifiedVehicles = rawReZonedVehicles,
            speedKmh = currentSpeed,
            vehicleInferenceSeq = lastObservedVehicleSeq,
            timestampMs = nowMs
        )
        val reZonedVehicles = distanceOutcome.sanitizedVehicles
        val nearestEgo = distanceOutcome.nearestEgoVehicle
        val isCollisionDanger = distanceOutcome.isFcwDangerConfirmed
        if (!isCollisionDanger) {
            soundManager.onCollisionDangerCleared()
        }
        val dynamicCollisionAlert = if (isCollisionDanger && nearestEgo != null) {
            buildCollisionAlert(nearestEgo.distanceMeters, nowMs)
        } else {
            null
        }
        val (fcwInc, _) = computeEpisodeIncrements(
            isCollisionDanger = isCollisionDanger,
            isLaneDeparting = state.laneState.isAnyDeparting,
            nowMs = nowMs
        )

        val activeSpeedLimit = if (state.isTrafficSignEnabled) {
            state.speedLimitState.activeLimitKmh
        } else {
            null
        }
        val isSpeeding = activeSpeedLimit != null && currentSpeed > activeSpeedLimit
        val updatedSignState = state.speedLimitState.copy(isOverspeeding = isSpeeding)

        val overspeedAlert = if (isSpeeding && activeSpeedLimit != null) {
            buildOverspeedAlert(currentSpeed, activeSpeedLimit, nowMs)
        } else {
            null
        }
        val overspeedSound = evaluateOverspeedAudioEdge(
            isSpeeding = isSpeeding,
            activeSpeedLimit = activeSpeedLimit,
            overspeedAlert = overspeedAlert,
            nowMs = nowMs
        )

        val existingAlert = state.activeAlert
        val isLaneAlertActive = existingAlert != null && (
            existingAlert.type == AlertType.LANE_DEPARTURE_LEFT ||
                existingAlert.type == AlertType.LANE_DEPARTURE_RIGHT
            )

        val nextAlert = when {
            isLaneAlertActive -> existingAlert
            dynamicCollisionAlert != null -> dynamicCollisionAlert
            overspeedAlert != null -> overspeedAlert
            existingAlert?.type == AlertType.FORWARD_COLLISION ||
                existingAlert?.type == AlertType.OVERSPEED -> null
            else -> existingAlert
        }

        val recordableSpeed = if (state.isSimulatedSpeedEnabled ||
            state.telemetry.signalState == GpsSignalState.ACTIVE
        ) {
            currentSpeed
        } else {
            0
        }
        val nextSummary = state.drivingSummary.copy(
            maxSpeedKmh = max(state.drivingSummary.maxSpeedKmh, recordableSpeed),
            forwardCollisionAlertCount = state.drivingSummary.forwardCollisionAlertCount + fcwInc
        )

        return state.copy(
            detectedVehicles = reZonedVehicles,
            nearestVehicleDistanceMeters = nearestEgo?.distanceMeters,
            speedLimitState = updatedSignState,
            supervisorTelemetry = adasSupervisor.telemetrySnapshot(),
            drivingSummary = nextSummary,
            activeAlert = nextAlert
        ) to (dynamicCollisionAlert ?: overspeedSound)
    }

    private fun buildCollisionAlert(
        distanceMeters: Float,
        timestampMs: Long
    ): AdasAlert {
        val formattedMeters = String.format(Locale.US, "%.1f", distanceMeters)
        return AdasAlert(
            type = AlertType.FORWARD_COLLISION,
            severity = AlertSeverity.WARNING,
            message = "YAKIN TAKİP UYARISI ($formattedMeters m)",
            spokenPhrase = null,
            distanceMeters = distanceMeters,
            timestampMs = timestampMs
        )
    }

    private fun buildOverspeedAlert(
        speedKmh: Int,
        limitKmh: Int,
        timestampMs: Long
    ): AdasAlert {
        return AdasAlert(
            type = AlertType.OVERSPEED,
            severity = AlertSeverity.WARNING,
            message = "HIZ SINIRI AŞILDI ($speedKmh / $limitKmh km/s)",
            spokenPhrase = "Hız sınırı aşıldı",
            timestampMs = timestampMs
        )
    }

    fun updatePermissions(
        hasCamera: Boolean,
        hasLocation: Boolean,
        hasAudioRecord: Boolean = _uiState.value.hasAudioRecordPermission,
        hasMediaRead: Boolean = _uiState.value.hasMediaReadPermission
    ) {
        _uiState.update { state ->
            val updatedDashcam = if (!hasAudioRecord && state.dashcamConfig.isAudioEnabled) {
                val safeCfg = state.dashcamConfig.copy(isAudioEnabled = false)
                settingsStore?.saveDashcamConfig(safeCfg)
                safeCfg
            } else {
                state.dashcamConfig
            }
            state.copy(
                hasCameraPermission = hasCamera,
                hasLocationPermission = hasLocation,
                hasAudioRecordPermission = hasAudioRecord,
                hasMediaReadPermission = hasMediaRead,
                dashcamConfig = updatedDashcam,
                cameraErrorMessage = if (hasCamera) null else state.cameraErrorMessage
            )
        }
        locationPermissionFlow.value = hasLocation
    }

    fun setInputMode(mode: InputSourceMode) {
        if (mode != InputSourceMode.LIVE_CAMERA) {
            dashcamController?.stopRecordingSafely(showSavedNotice = true)
        }
        visionCoordinator.clearCachedResults()
        lastObservedVehicleSeq = 0L
        adasSupervisor.resetForSourceSwitch {
            visionCoordinator.restoreStandardLaneProfile()
        }
        activeOverspeedLimitTracked = null
        wasOverspeedingState = false
        belowSpeedLimitSinceMs = 0L
        soundManager.resetOverspeedCooldown()
        _uiState.update { state ->
            val enableSimSpeed = mode == InputSourceMode.VIDEO_TEST
            val defaultSimKmh = if (enableSimSpeed && state.simulatedSpeedKmh == 0) {
                DEFAULT_TEST_SPEED_KMH
            } else {
                state.simulatedSpeedKmh
            }
            val updatedTelemetry = if (enableSimSpeed) {
                SpeedTelemetry(
                    speedKmh = defaultSimKmh,
                    rawSpeedMps = defaultSimKmh / 3.6f,
                    signalState = GpsSignalState.SIMULATED,
                    isSimulated = true
                )
            } else {
                SpeedTelemetry(
                    signalState = if (state.hasLocationPermission) {
                        GpsSignalState.SEARCHING
                    } else {
                        GpsSignalState.PERMISSION_MISSING
                    }
                )
            }
            simulatedModeFlow.value = enableSimSpeed
            state.copy(
                inputMode = mode,
                isSimulatedSpeedEnabled = enableSimSpeed,
                simulatedSpeedKmh = defaultSimKmh,
                telemetry = updatedTelemetry,
                isTestPanelExpanded = if (mode == InputSourceMode.VIDEO_TEST && state.selectedVideoUri == null) {
                    state.isTestPanelExpanded
                } else {
                    false
                },
                analysisFps = 0,
                cameraErrorMessage = null,
                detectedVehicles = emptyList(),
                nearestVehicleDistanceMeters = null,
                laneState = LaneState(calibratedCenterX = state.laneState.calibratedCenterX),
                speedLimitState = SpeedLimitState(),
                supervisorTelemetry = adasSupervisor.telemetrySnapshot(),
                supervisorDebugToast = null,
                videoViewportRect = if (mode == InputSourceMode.VIDEO_TEST) state.videoViewportRect else null,
                activeAlert = if (state.activeAlert?.type == AlertType.NONE) {
                    state.activeAlert
                } else {
                    null
                }
            )
        }
    }

    fun setLaneTrackingEnabled(enabled: Boolean) {
        visionCoordinator.setLaneTrackingEnabled(enabled)
        settingsStore?.setLaneTrackingEnabled(enabled)
        _uiState.update { state ->
            val clearLaneAlert = !enabled && (
                state.activeAlert?.type == AlertType.LANE_DEPARTURE_LEFT ||
                    state.activeAlert?.type == AlertType.LANE_DEPARTURE_RIGHT
                )
            state.copy(
                isLaneTrackingEnabled = enabled,
                laneState = if (enabled) {
                    state.laneState
                } else {
                    LaneState(calibratedCenterX = state.laneState.calibratedCenterX)
                },
                activeAlert = if (clearLaneAlert) null else state.activeAlert
            )
        }
    }

    fun toggleLaneTracking() {
        setLaneTrackingEnabled(!_uiState.value.isLaneTrackingEnabled)
    }

    fun recalibrateLaneCenter() {
        visionCoordinator.recalibrateLaneCenter()
        lastPersistedCenterX = PersistedAdasSettings.DEFAULT_LANE_CENTER_X
        lastCenterPersistTimestampMs = System.currentTimeMillis()
        settingsStore?.saveCalibratedLaneCenter(
            centerX = PersistedAdasSettings.DEFAULT_LANE_CENTER_X,
            hasSavedCalibration = false
        )
        val infoAlert = AdasAlert(
            type = AlertType.NONE,
            severity = AlertSeverity.INFO,
            message = "Şerit merkezi sıfırlandı • Otomatik kalibrasyon aktif"
        )
        _uiState.update { state ->
            state.copy(
                laneState = state.laneState.copy(
                    isLeftDeparting = false,
                    isRightDeparting = false,
                    calibratedCenterX = PersistedAdasSettings.DEFAULT_LANE_CENTER_X
                ),
                activeAlert = infoAlert
            )
        }
    }

    fun setTrafficSignEnabled(enabled: Boolean) {
        visionCoordinator.setTrafficSignEnabled(enabled)
        settingsStore?.setTrafficSignEnabled(enabled)
        if (!enabled) {
            activeOverspeedLimitTracked = null
            wasOverspeedingState = false
            belowSpeedLimitSinceMs = 0L
            soundManager.resetOverspeedCooldown()
        }
        _uiState.update { state ->
            val clearOverspeedAlert = !enabled && state.activeAlert?.type == AlertType.OVERSPEED
            state.copy(
                isTrafficSignEnabled = enabled,
                speedLimitState = if (enabled) state.speedLimitState else SpeedLimitState(),
                activeAlert = if (clearOverspeedAlert) null else state.activeAlert
            )
        }
    }

    fun toggleTrafficSignRecognition() {
        setTrafficSignEnabled(!_uiState.value.isTrafficSignEnabled)
    }

    fun setSimulatedSpeedEnabled(enabled: Boolean) {
        simulatedModeFlow.value = enabled
        var pendingSound: AdasAlert? = null
        var suppressAutoAudioSnapshot = false
        _uiState.update { state ->
            suppressAutoAudioSnapshot = state.isAudioMuted || state.isTestPanelExpanded
            val simSpeed = if (enabled && state.simulatedSpeedKmh == 0) {
                DEFAULT_TEST_SPEED_KMH
            } else {
                state.simulatedSpeedKmh
            }
            val updatedTelemetry = if (enabled) {
                SpeedTelemetry(
                    speedKmh = simSpeed,
                    rawSpeedMps = simSpeed / 3.6f,
                    signalState = GpsSignalState.SIMULATED,
                    isSimulated = true
                )
            } else {
                SpeedTelemetry(
                    signalState = if (state.hasLocationPermission) {
                        GpsSignalState.SEARCHING
                    } else {
                        GpsSignalState.PERMISSION_MISSING
                    }
                )
            }
            val reconciled = applySpeedAndOverspeedToState(
                state = state.copy(
                    isSimulatedSpeedEnabled = enabled,
                    simulatedSpeedKmh = simSpeed,
                    telemetry = updatedTelemetry
                ),
                nowMs = System.currentTimeMillis()
            )
            pendingSound = reconciled.second
            reconciled.first
        }
        pendingSound?.let { soundManager.triggerAlert(it, suppressAutoAudioSnapshot) }
    }

    fun setSimulatedSpeedKmh(speedKmh: Int) {
        val clamped = speedKmh.coerceIn(0, MAX_TEST_SPEED_KMH)
        var pendingSound: AdasAlert? = null
        var suppressAutoAudioSnapshot = false
        _uiState.update { state ->
            suppressAutoAudioSnapshot = state.isAudioMuted || state.isTestPanelExpanded
            val updatedTelemetry = if (state.isSimulatedSpeedEnabled) {
                SpeedTelemetry(
                    speedKmh = clamped,
                    rawSpeedMps = clamped / 3.6f,
                    signalState = GpsSignalState.SIMULATED,
                    isSimulated = true
                )
            } else {
                state.telemetry
            }
            val reconciled = applySpeedAndOverspeedToState(
                state = state.copy(
                    simulatedSpeedKmh = clamped,
                    telemetry = updatedTelemetry
                ),
                nowMs = System.currentTimeMillis()
            )
            pendingSound = reconciled.second
            reconciled.first
        }
        pendingSound?.let { soundManager.triggerAlert(it, suppressAutoAudioSnapshot) }
    }

    fun onVideoSelected(uri: Uri, displayName: String?) {
        dashcamController?.stopRecordingSafely(showSavedNotice = true)
        visionCoordinator.clearCachedResults()
        lastObservedVehicleSeq = 0L
        adasSupervisor.resetForSourceSwitch {
            visionCoordinator.restoreStandardLaneProfile()
        }
        activeOverspeedLimitTracked = null
        wasOverspeedingState = false
        belowSpeedLimitSinceMs = 0L
        soundManager.resetOverspeedCooldown()
        _uiState.update { state ->
            state.copy(
                selectedVideoUri = uri,
                selectedVideoName = displayName ?: "Seçilen Dashcam Videosu",
                isVideoPlaying = true,
                inputMode = InputSourceMode.VIDEO_TEST,
                isTestPanelExpanded = false,
                detectedVehicles = emptyList(),
                nearestVehicleDistanceMeters = null,
                laneState = LaneState(calibratedCenterX = state.laneState.calibratedCenterX),
                speedLimitState = SpeedLimitState(),
                supervisorTelemetry = adasSupervisor.telemetrySnapshot(),
                supervisorDebugToast = null,
                videoViewportRect = null,
                activeAlert = null
            )
        }
        if (!_uiState.value.isSimulatedSpeedEnabled) {
            setSimulatedSpeedEnabled(true)
        }
    }

    fun onVideoViewportChanged(rect: NormalizedRect) {
        _uiState.update { state ->
            if (state.videoViewportRect == rect) state else state.copy(videoViewportRect = rect)
        }
    }

    fun toggleVideoPlayback() {
        _uiState.update { state ->
            val nextPlaying = !state.isVideoPlaying
            val keepAlert = state.activeAlert?.type == AlertType.NONE ||
                (state.activeAlert?.type == AlertType.OVERSPEED && state.isSpeeding)
            state.copy(
                isVideoPlaying = nextPlaying,
                activeAlert = if (!nextPlaying && !keepAlert) {
                    null
                } else {
                    state.activeAlert
                }
            )
        }
    }

    fun toggleTestPanel() {
        _uiState.update { state ->
            state.copy(isTestPanelExpanded = !state.isTestPanelExpanded)
        }
    }

    fun toggleModuleStatusVisibility() {
        _uiState.update { state ->
            state.copy(isModuleStatusVisible = !state.isModuleStatusVisible)
        }
    }

    fun setAudioAlertsEnabled(enabled: Boolean) {
        val nextMuted = !enabled
        settingsStore?.setAudioAlertsEnabled(enabled)
        _uiState.update { state ->
            if (state.isAudioMuted == nextMuted) state else state.copy(isAudioMuted = nextMuted)
        }
    }

    fun toggleAudioMute() {
        val nextAlertsEnabled = _uiState.value.isAudioMuted
        setAudioAlertsEnabled(nextAlertsEnabled)
    }

    fun setDebugOverlayEnabled(enabled: Boolean) {
        settingsStore?.setDebugOverlayEnabled(enabled)
        _uiState.update { state ->
            state.copy(
                isDebugOverlayEnabled = enabled,
                supervisorDebugToast = if (enabled) state.supervisorDebugToast else null
            )
        }
    }

    fun setSupervisorEnabled(enabled: Boolean) {
        settingsStore?.setSupervisorEnabled(enabled)
        adasSupervisor.setEnabled(
            enabled = enabled,
            onRestoreStandardLaneProfile = { visionCoordinator.restoreStandardLaneProfile() }
        )
        val snapshotTelemetry = adasSupervisor.telemetrySnapshot()
        _uiState.update { state ->
            state.copy(
                isSupervisorEnabled = enabled,
                supervisorTelemetry = snapshotTelemetry,
                supervisorDebugToast = if (enabled) state.supervisorDebugToast else null
            )
        }
    }

    fun clearSupervisorDebugToast() {
        _uiState.update { state ->
            if (state.supervisorDebugToast == null) {
                state
            } else {
                state.copy(supervisorDebugToast = null)
            }
        }
    }

    private fun onSupervisorDebugToast(toast: SupervisorDebugToast) {
        val latestTelemetry = adasSupervisor.telemetrySnapshot()
        _uiState.update { state ->
            val shouldDisplayDebugPill = state.isSupervisorEnabled && state.isDebugOverlayEnabled
            state.copy(
                supervisorTelemetry = latestTelemetry,
                supervisorDebugToast = if (shouldDisplayDebugPill) toast else null
            )
        }
    }

    fun resetDrivingSummary() {
        synchronized(summaryLock) {
            isFcwEpisodeActive = false
            fcwClearSinceMs = -1L
            lastFcwCountedMs = -10_000L
            isLdwEpisodeActive = false
            lastLdwCountedMs = -10_000L
        }
        adasSupervisor.resetSessionCounters()
        val resetTelemetry = adasSupervisor.telemetrySnapshot()
        _uiState.update { state ->
            state.copy(
                drivingSummary = DrivingSessionSummary(),
                supervisorTelemetry = resetTelemetry
            )
        }
    }

    fun toggleDashcamRecording() {
        val snap = _uiState.value
        if (snap.inputMode != InputSourceMode.LIVE_CAMERA) {
            showDashcamNotice("Kayıt yalnızca canlı kamera modunda çalışır", isWarning = false)
            return
        }
        val controller = dashcamController
        if (controller == null) {
            showDashcamNotice("Kamera kayıt modülü başlatılamadı", isWarning = true)
            return
        }
        controller.toggleRecording(
            config = snap.dashcamConfig,
            isLiveCameraMode = true,
            hasCameraPermission = snap.hasCameraPermission
        )
    }

    fun updateDashcamConfig(newConfig: DashcamConfig) {
        val current = _uiState.value
        val isChangingResOrFps = newConfig.resolution != current.dashcamConfig.resolution ||
            newConfig.fps != current.dashcamConfig.fps
        if (current.dashcamRecordingState.isRecording && isChangingResOrFps) {
            notifyDashcamLockedDuringRecording()
            return
        }
        settingsStore?.saveDashcamConfig(newConfig)
        _uiState.update { state ->
            if (state.dashcamConfig == newConfig) state else state.copy(dashcamConfig = newConfig)
        }
    }

    fun notifyDashcamLockedDuringRecording() {
        showDashcamNotice(
            message = "Çözünürlük ve FPS değiştirmek için önce kaydı durdurun",
            isWarning = false
        )
    }

    /**
     * Opens the in-app "Kaydedilen Videolar" gallery while pausing ADAS CV & audio alerts.
     * Returns false (and shows a smoked Liquid Glass warning toast) if a Dashcam recording is active.
     */
    fun requestOpenRecordedVideos(): Boolean {
        val snap = _uiState.value
        if (snap.dashcamRecordingState.isRecording) {
            showDashcamNotice(
                message = "Kayıtları izlemek için önce aktif kaydı durdurun",
                isWarning = true
            )
            return false
        }

        visionCoordinator.setPaused(true)
        soundManager.onCollisionDangerCleared()
        _uiState.update { state ->
            state.copy(
                isRecordingsGalleryOpen = true,
                activePlayerVideo = null,
                pendingDeleteVideo = null,
                pendingDeleteIntentSender = null,
                analysisFps = 0,
                detectedVehicles = emptyList(),
                nearestVehicleDistanceMeters = null,
                activeAlert = null
            )
        }
        refreshRecordedVideos()
        return true
    }

    fun closeRecordedVideos() {
        awaitingScopedDeleteVideo = null
        visionCoordinator.setPaused(false)
        _uiState.update { state ->
            state.copy(
                isRecordingsGalleryOpen = false,
                activePlayerVideo = null,
                pendingDeleteVideo = null,
                pendingDeleteIntentSender = null
            )
        }
    }

    fun refreshRecordedVideos() {
        val repo = dashcamMediaRepository ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRecordingsLoading = true) }
            val loaded = repo.loadRecordedVideos()
            _uiState.update { state ->
                val activeStillExists = state.activePlayerVideo?.let { current ->
                    loaded.firstOrNull { it.id == current.id }
                }
                state.copy(
                    recordedVideos = loaded,
                    isRecordingsLoading = false,
                    activePlayerVideo = activeStillExists
                )
            }
        }
    }

    fun onMediaReadPermissionResult(granted: Boolean) {
        _uiState.update { state ->
            if (state.hasMediaReadPermission == granted) {
                state
            } else {
                state.copy(hasMediaReadPermission = granted)
            }
        }
        if (_uiState.value.isRecordingsGalleryOpen) {
            refreshRecordedVideos()
        }
    }

    fun openRecordedVideoInPlayer(item: DashcamVideoItem) {
        _uiState.update { state ->
            state.copy(
                activePlayerVideo = item,
                pendingDeleteVideo = null
            )
        }
    }

    fun closeRecordedVideoPlayer() {
        _uiState.update { state ->
            state.copy(
                activePlayerVideo = null,
                pendingDeleteVideo = null
            )
        }
    }

    fun testRecordedVideoInAdas(item: DashcamVideoItem) {
        awaitingScopedDeleteVideo = null
        visionCoordinator.setPaused(false)
        _uiState.update { state ->
            state.copy(
                isRecordingsGalleryOpen = false,
                activePlayerVideo = null,
                pendingDeleteVideo = null,
                pendingDeleteIntentSender = null,
                isTestPanelExpanded = false
            )
        }
        onVideoSelected(item.contentUri, item.displayName)
    }

    fun requestDeleteRecordedVideo(item: DashcamVideoItem) {
        _uiState.update { state ->
            state.copy(pendingDeleteVideo = item)
        }
    }

    fun dismissDeleteRecordedVideoDialog() {
        _uiState.update { state ->
            state.copy(pendingDeleteVideo = null)
        }
    }

    fun confirmDeleteRecordedVideo(item: DashcamVideoItem) {
        val repo = dashcamMediaRepository
        if (repo == null) {
            dismissDeleteRecordedVideoDialog()
            return
        }
        viewModelScope.launch {
            when (val result = repo.deleteRecording(item.contentUri)) {
                is DeleteVideoResult.Deleted -> {
                    awaitingScopedDeleteVideo = null
                    applyRemovedRecordingToState(item.id)
                    refreshRecordedVideos()
                }
                is DeleteVideoResult.RequiresUserConfirmation -> {
                    awaitingScopedDeleteVideo = item
                    _uiState.update { state ->
                        state.copy(
                            pendingDeleteVideo = null,
                            pendingDeleteIntentSender = result.intentSender
                        )
                    }
                }
                is DeleteVideoResult.Failed -> {
                    awaitingScopedDeleteVideo = null
                    _uiState.update { state ->
                        state.copy(pendingDeleteVideo = null)
                    }
                }
            }
        }
    }

    fun consumePendingDeleteIntentSender() {
        _uiState.update { state ->
            if (state.pendingDeleteIntentSender == null) {
                state
            } else {
                state.copy(pendingDeleteIntentSender = null)
            }
        }
    }

    fun onSystemDeleteRequestResult(approved: Boolean) {
        val target = awaitingScopedDeleteVideo
        awaitingScopedDeleteVideo = null
        if (approved && target != null) {
            dashcamMediaRepository?.evictThumbnail(target.contentUri)
            applyRemovedRecordingToState(target.id)
        }
        if (_uiState.value.isRecordingsGalleryOpen) {
            refreshRecordedVideos()
        }
    }

    private fun applyRemovedRecordingToState(removedId: Long) {
        _uiState.update { state ->
            val updatedList = state.recordedVideos.filterNot { it.id == removedId }
            val nextPlayerVideo = state.activePlayerVideo?.takeIf { it.id != removedId }
            state.copy(
                recordedVideos = updatedList,
                activePlayerVideo = nextPlayerVideo,
                pendingDeleteVideo = null,
                pendingDeleteIntentSender = null
            )
        }
    }

    fun setDashcamAudioRecordingEnabled(enabled: Boolean) {
        val updated = _uiState.value.dashcamConfig.copy(isAudioEnabled = enabled)
        updateDashcamConfig(updated)
    }

    fun onAudioPermissionResult(granted: Boolean) {
        _uiState.update { state ->
            val updatedConfig = state.dashcamConfig.copy(isAudioEnabled = granted)
            settingsStore?.saveDashcamConfig(updatedConfig)
            state.copy(
                hasAudioRecordPermission = granted,
                dashcamConfig = updatedConfig
            )
        }
        if (!granted) {
            showDashcamNotice("Mikrofon izni verilmedi • Sessiz video kaydı aktif", isWarning = false)
        }
    }

    private fun onDashcamRecordingStateChanged(recordingState: DashcamRecordingState) {
        _uiState.update { state ->
            if (state.dashcamRecordingState == recordingState) {
                state
            } else {
                state.copy(dashcamRecordingState = recordingState)
            }
        }
    }

    private fun showDashcamNotice(message: String, isWarning: Boolean) {
        val notice = AdasAlert(
            type = AlertType.NONE,
            severity = if (isWarning) AlertSeverity.WARNING else AlertSeverity.INFO,
            message = message
        )
        _uiState.update { state ->
            val hasHigherPriorityDrivingAlert = state.activeAlert != null &&
                state.activeAlert.type != AlertType.NONE
            if (hasHigherPriorityDrivingAlert) {
                state
            } else {
                state.copy(activeAlert = notice)
            }
        }
    }

    fun onAppForegrounded() {
        soundManager.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        dashcamController?.stopRecordingSafely(showSavedNotice = false)
        soundManager.onAppBackgrounded()
    }

    fun triggerAudioSelfTest() {
        val testAlert = AdasAlert(
            type = AlertType.NONE,
            severity = AlertSeverity.INFO,
            message = "Sesli uyarı testi aktif",
            spokenPhrase = "ADAS sesli uyarı sistemi aktif."
        )
        _uiState.update { it.copy(activeAlert = testAlert) }
        if (!_uiState.value.isAudioMuted) {
            soundManager.testAudioAlert()
        }
    }

    fun clearActiveAlert() {
        _uiState.update { state ->
            if (state.activeAlert?.type == AlertType.OVERSPEED && state.isSpeeding) {
                state
            } else {
                state.copy(activeAlert = null)
            }
        }
    }

    fun onFpsUpdated(fps: Int) {
        _uiState.update { state ->
            if (state.analysisFps == fps) state else state.copy(analysisFps = fps)
        }
    }

    fun onCameraError(message: String) {
        _uiState.update { state ->
            state.copy(cameraErrorMessage = message)
        }
    }

    override fun onCleared() {
        dashcamController?.release()
        dashcamMediaRepository?.clearCache()
        adasSupervisor.close()
        visionCoordinator.release()
        soundManager.release()
        super.onCleared()
    }

    companion object {
        private const val DEFAULT_TEST_SPEED_KMH = 50
        private const val MAX_TEST_SPEED_KMH = 160
        private const val OVERSPEED_REARM_BELOW_MS = 1_200L
        private const val FCW_EPISODE_DEBOUNCE_MS = 2_000L
        private const val FCW_EPISODE_CLEAR_MS = 800L
        private const val LDW_EPISODE_DEBOUNCE_MS = 2_500L
    }
}
