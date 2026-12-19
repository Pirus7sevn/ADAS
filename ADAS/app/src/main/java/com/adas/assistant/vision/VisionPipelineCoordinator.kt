package com.adas.assistant.vision

import android.graphics.Bitmap
import com.adas.assistant.camera.FrameConsumer
import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.SpeedLimitState
import com.adas.assistant.supervisor.AdasSupervisor
import com.adas.assistant.vision.lane.LaneDetector
import com.adas.assistant.vision.sign.SpeedSignDetector
import com.adas.assistant.vision.vehicle.VehicleDetector
import com.adas.assistant.vision.vehicle.VehiclePersistenceTracker
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class VisionFrameResult(
    val vehicles: List<DetectedVehicle>,
    val laneState: LaneState,
    val speedLimitState: SpeedLimitState = SpeedLimitState(),
    val isLowLightMode: Boolean = false,
    val ambientLuma: Int = 128,
    val sourceAspectRatio: Float,
    val timestampMs: Long,
    val vehicleInferenceSeq: Long = 0L
)

/**
 * Decoupled multi-rate CV coordinator preserving 45-50 FPS HUD smoothness:
 * - Fast 320x180 OpenCV/Kotlin LaneDetector runs on [laneExecutor] on every incoming frame (16 ms floor).
 * - EfficientDet-Lite0 VehicleDetector runs asynchronously on [vehicleExecutor] every ~66 ms (~15 Hz).
 * - SpeedSignDetector (red-ring ROI finder + bundled offline ML Kit OCR) runs asynchronously on
 *   [signExecutor] every ~180 ms (~5.5 Hz) on an isolated upper-frame strip copy.
 */
class VisionPipelineCoordinator(
    private val vehicleDetector: VehicleDetector,
    private val laneDetector: LaneDetector,
    private val speedSignDetector: SpeedSignDetector,
    private val supervisor: AdasSupervisor? = null,
    private val onResult: (VisionFrameResult) -> Unit,
    private val minLaneIntervalMs: Long = DEFAULT_MIN_LANE_INTERVAL_MS,
    private val minVehicleIntervalMs: Long = DEFAULT_MIN_VEHICLE_INTERVAL_MS,
    private val minSignIntervalMs: Long = DEFAULT_MIN_SIGN_INTERVAL_MS
) : FrameConsumer {

    private val laneExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val vehicleExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val signExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val vehicleTracker = VehiclePersistenceTracker(
        egoHoldDurationMs = 850L,
        sideHoldDurationMs = 450L
    )

    private val isLaneBusy = AtomicBoolean(false)
    private val isVehicleBusy = AtomicBoolean(false)
    private val isSignBusy = AtomicBoolean(false)

    private val lastLaneProcessedMs = AtomicLong(0L)
    private val lastVehicleProcessedMs = AtomicLong(0L)
    private val lastSignProcessedMs = AtomicLong(0L)
    private val lastAcceptedFrameMs = AtomicLong(0L)
    private val vehicleInferenceSeq = AtomicLong(0L)

    private val laneTrackingEnabled = AtomicBoolean(true)
    private val trafficSignEnabled = AtomicBoolean(true)
    private val isPipelinePaused = AtomicBoolean(false)

    private val latestVehicles = AtomicReference<List<DetectedVehicle>>(emptyList())
    private val latestLaneState = AtomicReference(LaneState())
    private val latestSpeedLimitState = AtomicReference(SpeedLimitState())
    private val latestAspectRatio = AtomicReference(16f / 9f)

    val isVehicleModelLoaded: Boolean
        get() = vehicleDetector.isModelAvailable

    val vehicleModelStatusMessage: String?
        get() = vehicleDetector.statusMessage

    val isOpenCvInitialized: Boolean
        get() = laneDetector.isInitialized

    val openCvStatusMessage: String?
        get() = laneDetector.statusMessage

    val isTrafficSignDetectorReady: Boolean
        get() = speedSignDetector.isReady

    val trafficSignStatusMessage: String?
        get() = speedSignDetector.statusMessage

    fun clearCachedResults() {
        latestVehicles.set(emptyList())
        latestLaneState.set(LaneState())
        latestSpeedLimitState.set(SpeedLimitState())
        vehicleInferenceSeq.set(0L)
        vehicleTracker.reset()
        try {
            laneExecutor.execute { laneDetector.resetTracking() }
        } catch (_: RejectedExecutionException) {
            // Ignore if shutting down
        }
        try {
            signExecutor.execute { speedSignDetector.resetTracking() }
        } catch (_: RejectedExecutionException) {
            // Ignore if shutting down
        }
    }

    fun setLaneTrackingEnabled(enabled: Boolean) {
        val changed = laneTrackingEnabled.getAndSet(enabled) != enabled
        if (changed && !enabled) {
            latestLaneState.set(LaneState())
            try {
                laneExecutor.execute { laneDetector.resetTracking() }
            } catch (_: RejectedExecutionException) {
                // Ignore if shutting down
            }
        }
    }

    fun recalibrateLaneCenter() {
        try {
            laneExecutor.execute { laneDetector.recalibrateCenter() }
        } catch (_: RejectedExecutionException) {
            // Ignore if shutting down
        }
    }

    fun restoreLaneCenterCalibration(centerX: Float, hasSavedCalibration: Boolean) {
        try {
            laneExecutor.execute {
                laneDetector.restoreCalibratedCenter(centerX, hasSavedCalibration)
            }
        } catch (_: RejectedExecutionException) {
            // Ignore if shutting down
        }
    }

    fun restoreStandardLaneProfile() {
        laneDetector.setThresholdProfile(LaneThresholdProfile.STANDART)
    }

    fun setPaused(paused: Boolean) {
        val changed = isPipelinePaused.getAndSet(paused) != paused
        if (changed && paused) {
            clearCachedResults()
        }
    }

    fun setTrafficSignEnabled(enabled: Boolean) {
        val changed = trafficSignEnabled.getAndSet(enabled) != enabled
        if (changed && !enabled) {
            latestSpeedLimitState.set(SpeedLimitState())
            try {
                signExecutor.execute { speedSignDetector.resetTracking() }
            } catch (_: RejectedExecutionException) {
                // Ignore if shutting down
            }
        }
    }

    override fun canAcceptFrame(timestampMs: Long): Boolean {
        if (isPipelinePaused.get()) return false
        val hasLanes = laneTrackingEnabled.get() && laneDetector.isInitialized
        val hasVehicles = vehicleDetector.isModelAvailable
        val hasSigns = trafficSignEnabled.get() && speedSignDetector.isReady
        if (!hasLanes && !hasVehicles && !hasSigns) return false

        if (hasLanes) {
            return !isLaneBusy.get() && (timestampMs - lastLaneProcessedMs.get()) >= minLaneIntervalMs
        }
        // When lane tracking is disabled, pace acceptance smoothly to unique incoming frames (up to 60 Hz floor)
        // so TSR (45ms), VehicleDetector (66ms), and HUD persistence ticks run at real video/camera frame cadence.
        return (timestampMs - lastAcceptedFrameMs.get()) >= minLaneIntervalMs
    }

    override fun onFrame(bitmap: Bitmap, timestampMs: Long, ownsBitmap: Boolean) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return
        }
        if (isPipelinePaused.get()) {
            if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
            return
        }

        val runLanes = laneTrackingEnabled.get() && laneDetector.isInitialized
        val runVehiclesModel = vehicleDetector.isModelAvailable
        val runSigns = trafficSignEnabled.get() && speedSignDetector.isReady

        if (!runLanes && !runVehiclesModel && !runSigns) {
            if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
            return
        }
        lastAcceptedFrameMs.set(timestampMs)

        val fullFrameWidth = bitmap.width
        val fullFrameHeight = bitmap.height
        val frameAspect = if (fullFrameHeight > 0) {
            fullFrameWidth.toFloat() / fullFrameHeight.toFloat()
        } else {
            16f / 9f
        }

        // 1. Background TSR / Speed Sign OCR (~180 ms cadence on isolated upper-65% strip copy)
        val shouldDispatchSigns = runSigns &&
            fullFrameWidth >= 32 &&
            fullFrameHeight >= 32 &&
            (timestampMs - lastSignProcessedMs.get()) >= minSignIntervalMs &&
            isSignBusy.compareAndSet(false, true)

        if (shouldDispatchSigns) {
            lastSignProcessedMs.set(timestampMs)
            val stripHeight = (fullFrameHeight * SIGN_STRIP_HEIGHT_RATIO)
                .toInt()
                .coerceIn(32, fullFrameHeight)
            val signStripCopy = try {
                val sub = Bitmap.createBitmap(bitmap, 0, 0, fullFrameWidth, stripHeight)
                if (sub === bitmap) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    sub
                }
            } catch (_: Throwable) {
                null
            }

            if (signStripCopy != null) {
                val snapshotBoxes = latestVehicles.get().map { it.normalizedBox }
                try {
                    signExecutor.execute {
                        try {
                            val previousState = latestSpeedLimitState.get()
                            val updatedSignState = speedSignDetector.detectSpeedLimit(
                                upperBitmap = signStripCopy,
                                fullFrameHeight = fullFrameHeight,
                                vehicleBoxes = snapshotBoxes,
                                timestampMs = timestampMs,
                                supervisor = supervisor,
                                onImmediateCandidates = { fastState ->
                                    latestSpeedLimitState.set(fastState)
                                    if (fastState.debugCandidates != previousState.debugCandidates) {
                                        onResult(
                                            VisionFrameResult(
                                                vehicles = latestVehicles.get(),
                                                laneState = if (runLanes) latestLaneState.get() else LaneState(),
                                                speedLimitState = fastState,
                                                isLowLightMode = vehicleDetector.isLowLightAdapted,
                                                ambientLuma = vehicleDetector.lastAmbientLuma,
                                                sourceAspectRatio = frameAspect,
                                                timestampMs = timestampMs,
                                                vehicleInferenceSeq = vehicleInferenceSeq.get()
                                            )
                                        )
                                    }
                                },
                                onAsyncRecoveredState = { recoveredSignState ->
                                    if (trafficSignEnabled.get()) {
                                        latestSpeedLimitState.set(recoveredSignState)
                                        onResult(
                                            VisionFrameResult(
                                                vehicles = latestVehicles.get(),
                                                laneState = if (laneTrackingEnabled.get()) {
                                                    latestLaneState.get()
                                                } else {
                                                    LaneState()
                                                },
                                                speedLimitState = recoveredSignState,
                                                isLowLightMode = vehicleDetector.isLowLightAdapted,
                                                ambientLuma = vehicleDetector.lastAmbientLuma,
                                                sourceAspectRatio = latestAspectRatio.get(),
                                                timestampMs = System.currentTimeMillis(),
                                                vehicleInferenceSeq = vehicleInferenceSeq.get()
                                            )
                                        )
                                    }
                                }
                            )
                            latestSpeedLimitState.set(updatedSignState)
                            val hasImmediateSignUpdate =
                                updatedSignState.activeLimitKmh != previousState.activeLimitKmh ||
                                    updatedSignState.debugCandidates != previousState.debugCandidates
                            if ((!runLanes && !runVehiclesModel) || hasImmediateSignUpdate) {
                                onResult(
                                    VisionFrameResult(
                                        vehicles = latestVehicles.get(),
                                        laneState = if (runLanes) latestLaneState.get() else LaneState(),
                                        speedLimitState = updatedSignState,
                                        isLowLightMode = vehicleDetector.isLowLightAdapted,
                                        ambientLuma = vehicleDetector.lastAmbientLuma,
                                        sourceAspectRatio = frameAspect,
                                        timestampMs = timestampMs,
                                        vehicleInferenceSeq = vehicleInferenceSeq.get()
                                    )
                                )
                            }
                        } finally {
                            if (!signStripCopy.isRecycled) {
                                signStripCopy.recycle()
                            }
                            isSignBusy.set(false)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    if (!signStripCopy.isRecycled) {
                        signStripCopy.recycle()
                    }
                    isSignBusy.set(false)
                }
            } else {
                isSignBusy.set(false)
            }
        }

        // 2. Background Vehicle Detection (~66 ms cadence)
        val shouldDispatchVehicles = runVehiclesModel &&
            (timestampMs - lastVehicleProcessedMs.get()) >= minVehicleIntervalMs &&
            isVehicleBusy.compareAndSet(false, true)

        if (shouldDispatchVehicles) {
            lastVehicleProcessedMs.set(timestampMs)
            val vehicleCopy = if (!runLanes && ownsBitmap) {
                bitmap
            } else {
                try {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                } catch (_: Throwable) {
                    null
                }
            }
            if (vehicleCopy != null) {
                try {
                    vehicleExecutor.execute {
                        try {
                            val rawDetected = vehicleDetector.detectVehicles(vehicleCopy)
                            val persisted = vehicleTracker.onDetectionsUpdated(rawDetected, timestampMs)
                            val currentSeq = vehicleInferenceSeq.incrementAndGet()
                            latestVehicles.set(persisted)
                            latestAspectRatio.set(frameAspect)
                            if (!runLanes) {
                                val signState = if (trafficSignEnabled.get()) {
                                    speedSignDetector.currentState(timestampMs)
                                } else {
                                    SpeedLimitState()
                                }
                                latestSpeedLimitState.set(signState)
                                onResult(
                                    VisionFrameResult(
                                        vehicles = persisted,
                                        laneState = LaneState(),
                                        speedLimitState = signState,
                                        isLowLightMode = vehicleDetector.isLowLightAdapted,
                                        ambientLuma = vehicleDetector.lastAmbientLuma,
                                        sourceAspectRatio = frameAspect,
                                        timestampMs = timestampMs,
                                        vehicleInferenceSeq = currentSeq
                                    )
                                )
                            }
                        } finally {
                            if (!vehicleCopy.isRecycled) {
                                vehicleCopy.recycle()
                            }
                            isVehicleBusy.set(false)
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    if (!vehicleCopy.isRecycled) {
                        vehicleCopy.recycle()
                    }
                    isVehicleBusy.set(false)
                }
            } else {
                isVehicleBusy.set(false)
            }
            if (!runLanes) return
        }

        // 3. Fast High-FPS Lane Detection (16 ms floor)
        if (!runLanes) {
            // Keep vehicle ghost-hold expiration ticking smoothly even when LDW is turned off
            if (!shouldDispatchVehicles) {
                val prevVehicles = latestVehicles.get()
                val tickedVehicles = vehicleTracker.onHudFrameTick(timestampMs)
                if (tickedVehicles.size != prevVehicles.size) {
                    latestVehicles.set(tickedVehicles)
                    val signState = if (trafficSignEnabled.get()) {
                        speedSignDetector.currentState(timestampMs)
                    } else {
                        SpeedLimitState()
                    }
                    onResult(
                        VisionFrameResult(
                            vehicles = tickedVehicles,
                            laneState = LaneState(),
                            speedLimitState = signState,
                            isLowLightMode = vehicleDetector.isLowLightAdapted,
                            ambientLuma = vehicleDetector.lastAmbientLuma,
                            sourceAspectRatio = frameAspect,
                            timestampMs = timestampMs,
                            vehicleInferenceSeq = vehicleInferenceSeq.get()
                        )
                    )
                }
            }
            if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
            return
        }

        if ((timestampMs - lastLaneProcessedMs.get()) < minLaneIntervalMs ||
            !isLaneBusy.compareAndSet(false, true)
        ) {
            if (ownsBitmap && !bitmap.isRecycled) bitmap.recycle()
            return
        }

        lastLaneProcessedMs.set(timestampMs)

        try {
            laneExecutor.execute {
                try {
                    latestAspectRatio.set(frameAspect)
                    val currentVehicles = vehicleTracker.onHudFrameTick(timestampMs)
                    latestVehicles.set(currentVehicles)
                    val vehicleBoxes = currentVehicles.map { it.normalizedBox }
                    val rawLanes = laneDetector.detectLanes(bitmap, vehicleBoxes, timestampMs)
                    val lanes = supervisor?.superviseLaneFrame(
                        rawLaneState = rawLanes,
                        avgLuma = vehicleDetector.lastAmbientLuma,
                        roiMeanLuma = laneDetector.lastRoiMeanLuma,
                        sourceAspectRatio = frameAspect,
                        timestampMs = timestampMs,
                        onResetLaneTracker = { laneDetector.resetState() },
                        onApplyProfile = { profile -> laneDetector.setThresholdProfile(profile) }
                    ) ?: rawLanes
                    latestLaneState.set(lanes)

                    val currentSignState = if (trafficSignEnabled.get()) {
                        speedSignDetector.currentState(timestampMs)
                    } else {
                        SpeedLimitState()
                    }
                    latestSpeedLimitState.set(currentSignState)

                    onResult(
                        VisionFrameResult(
                            vehicles = currentVehicles,
                            laneState = lanes,
                            speedLimitState = currentSignState,
                            isLowLightMode = vehicleDetector.isLowLightAdapted,
                            ambientLuma = vehicleDetector.lastAmbientLuma,
                            sourceAspectRatio = frameAspect,
                            timestampMs = timestampMs,
                            vehicleInferenceSeq = vehicleInferenceSeq.get()
                        )
                    )
                } finally {
                    if (ownsBitmap && !bitmap.isRecycled) {
                        bitmap.recycle()
                    }
                    isLaneBusy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            if (ownsBitmap && !bitmap.isRecycled) {
                bitmap.recycle()
            }
            isLaneBusy.set(false)
        }
    }

    fun release() {
        try {
            vehicleExecutor.execute { vehicleDetector.close() }
        } catch (_: RejectedExecutionException) {
            // Already shutting down
        } finally {
            vehicleExecutor.shutdown()
        }

        try {
            laneExecutor.execute { laneDetector.close() }
        } catch (_: RejectedExecutionException) {
            // Already shutting down
        } finally {
            laneExecutor.shutdown()
        }

        try {
            signExecutor.execute { speedSignDetector.close() }
        } catch (_: RejectedExecutionException) {
            // Already shutting down
        } finally {
            signExecutor.shutdown()
        }
    }

    companion object {
        private const val DEFAULT_MIN_LANE_INTERVAL_MS = 16L
        private const val DEFAULT_MIN_VEHICLE_INTERVAL_MS = 66L
        private const val DEFAULT_MIN_SIGN_INTERVAL_MS = 45L
        private const val SIGN_STRIP_HEIGHT_RATIO = 0.58f
    }
}
