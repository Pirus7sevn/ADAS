package com.adas.assistant.supervisor

import android.graphics.Bitmap
import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.NormalizedRect
import com.adas.assistant.core.model.SupervisorDebugToast
import com.adas.assistant.core.model.SupervisorTelemetry

/**
 * Closed-loop offline Self-Healing Supervisor (< 0.1 ms/frame synchronous overhead):
 * - Coordinates [LaneWatchdog], [TsrRecoveryAgent], and [DistanceSanityFilter].
 * - When disabled via Settings ("Öz-Denetleyici (Auto-Heal)"), bypasses all interventions
 *   cleanly and preserves exact V2.5 pipeline behavior.
 */
class AdasSupervisor(
    initialEnabled: Boolean = true,
    private val currentSpeedProvider: () -> Int,
    private val onDebugToast: (SupervisorDebugToast) -> Unit = {}
) {
    val laneWatchdog = LaneWatchdog()
    val tsrRecoveryAgent = TsrRecoveryAgent()
    val distanceSanityFilter = DistanceSanityFilter()

    @Volatile
    var isEnabled: Boolean = initialEnabled
        private set

    fun setEnabled(
        enabled: Boolean,
        onRestoreStandardLaneProfile: () -> Unit = {}
    ) {
        val changed = isEnabled != enabled
        isEnabled = enabled
        if (changed && !enabled) {
            tsrRecoveryAgent.cancelActiveRecovery()
            laneWatchdog.resetTrackingState(resetProfileToStandard = true)
            distanceSanityFilter.resetTrackingState()
            onRestoreStandardLaneProfile()
        }
    }

    fun resetForSourceSwitch(onRestoreStandardLaneProfile: () -> Unit = {}) {
        tsrRecoveryAgent.cancelActiveRecovery()
        laneWatchdog.resetTrackingState(resetProfileToStandard = !isEnabled)
        distanceSanityFilter.resetTrackingState()
        if (!isEnabled) {
            onRestoreStandardLaneProfile()
        }
    }

    fun resetSessionCounters() {
        laneWatchdog.resetSessionCounters()
        tsrRecoveryAgent.resetSessionCounters()
        distanceSanityFilter.resetSessionCounters()
    }

    fun telemetrySnapshot(): SupervisorTelemetry {
        val profile = if (isEnabled) {
            laneWatchdog.currentProfile()
        } else {
            LaneThresholdProfile.STANDART
        }
        return SupervisorTelemetry(
            activeLaneProfile = profile,
            laneAutoResetCount = laneWatchdog.currentAutoResetCount(),
            signRecoveryCount = tsrRecoveryAgent.currentRecoveryCount(),
            suppressedFalseAlarmCount = distanceSanityFilter.currentSuppressedCount()
        )
    }

    fun superviseLaneFrame(
        rawLaneState: LaneState,
        avgLuma: Int,
        roiMeanLuma: Int,
        sourceAspectRatio: Float,
        timestampMs: Long,
        onResetLaneTracker: () -> Unit,
        onApplyProfile: (LaneThresholdProfile) -> Unit
    ): LaneState {
        if (!isEnabled) {
            return rawLaneState
        }

        val decision = laneWatchdog.inspectAndHeal(
            rawLaneState = rawLaneState,
            avgLuma = avgLuma,
            roiMeanLuma = roiMeanLuma,
            sourceAspectRatio = sourceAspectRatio,
            timestampMs = timestampMs,
            onResetLaneTracker = onResetLaneTracker,
            onApplyProfile = onApplyProfile
        )

        val toastText = decision.debugToastMessage
        if (decision.triggeredAutoReset && toastText != null) {
            onDebugToast(
                SupervisorDebugToast(
                    message = toastText,
                    timestampMs = timestampMs
                )
            )
        }
        return decision.effectiveLaneState
    }

    fun evaluatePass1SignSanity(
        detectedSpeedKmh: Int,
        ringCircularityScore: Float,
        rawHighConfidence: Boolean
    ): Boolean {
        if (!isEnabled) {
            return rawHighConfidence
        }
        val verdict = tsrRecoveryAgent.evaluateSpeedContextSanity(
            detectedSpeedKmh = detectedSpeedKmh,
            currentSpeedKmh = currentSpeedProvider(),
            ringCircularityScore = ringCircularityScore,
            rawHighConfidence = rawHighConfidence
        )
        if (verdict.gatedHighwayLowSpeedAnomaly) {
            distanceSanityFilter.incrementSuppressedFalseAlarm()
        }
        return verdict.allowSingleFrameConfirm
    }

    fun canScheduleTsrRecovery(): Boolean {
        return isEnabled && tsrRecoveryAgent.canScheduleRecovery()
    }

    fun submitTsrCandidateRecovery(
        candidateCropBitmap: Bitmap,
        candidateBox: NormalizedRect,
        ringCircularityScore: Float,
        timestampMs: Long,
        onRecoveredSign: (TsrRecoveryResult) -> Unit
    ): Boolean {
        if (!isEnabled) {
            if (!candidateCropBitmap.isRecycled) {
                candidateCropBitmap.recycle()
            }
            return false
        }
        return tsrRecoveryAgent.submitCandidateForRecovery(
            candidateCropBitmap = candidateCropBitmap,
            candidateBox = candidateBox,
            ringCircularityScore = ringCircularityScore,
            currentSpeedProvider = currentSpeedProvider,
            timestampMs = timestampMs,
            onRecovered = { result ->
                if (isEnabled) {
                    onRecoveredSign(result)
                    onDebugToast(
                        SupervisorDebugToast(
                            message = result.debugToastMessage,
                            timestampMs = result.timestampMs
                        )
                    )
                }
            }
        )
    }

    fun superviseLeadDistance(
        classifiedVehicles: List<DetectedVehicle>,
        speedKmh: Int,
        vehicleInferenceSeq: Long,
        timestampMs: Long
    ): DistanceSanityOutcome {
        if (!isEnabled) {
            val nearestEgo = classifiedVehicles
                .filter { it.isInEgoCorridor }
                .minByOrNull { it.distanceMeters }
            val isDanger = nearestEgo != null && nearestEgo.zone == DistanceZone.DANGER
            return DistanceSanityOutcome(
                sanitizedVehicles = classifiedVehicles,
                nearestEgoVehicle = nearestEgo,
                isFcwDangerConfirmed = isDanger,
                totalSuppressedFalseAlarms = distanceSanityFilter.currentSuppressedCount()
            )
        }

        return distanceSanityFilter.evaluate(
            classifiedVehicles = classifiedVehicles,
            speedKmh = speedKmh,
            vehicleInferenceSeq = vehicleInferenceSeq,
            timestampMs = timestampMs
        )
    }

    fun close() {
        tsrRecoveryAgent.close()
    }
}
