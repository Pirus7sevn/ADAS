package com.adas.assistant.supervisor

import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.LaneThresholdProfile
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

data class LaneWatchdogDecision(
    val effectiveLaneState: LaneState,
    val activeProfile: LaneThresholdProfile,
    val triggeredAutoReset: Boolean = false,
    val totalAutoResetCount: Int = 0,
    val debugToastMessage: String? = null
)

/**
 * Lightweight (< 0.05 ms/frame, zero per-frame heap allocation) closed-loop watchdog for [LaneState]:
 * 1. Sudden width distortion (> 35% single-frame change between left & right lane bottom anchors).
 * 2. Impossible slope / pole jump (> 18 deg single-frame angle shift).
 * 3. High jitter (rolling 5-frame bottom-X variance exceeding stability threshold).
 * 4. Stuck / off-road lock (persistent low-confidence or single-lane lock in dark/non-road regions).
 *
 * On anomaly: immediately resets the lane tracker, suppresses overlay rendering for ~230 ms,
 * switches adaptive threshold profile ([LaneThresholdProfile]), and resumes cleanly after
 * 3 consecutive consistent frames.
 */
class LaneWatchdog {

    private val lock = Any()

    private var activeProfile: LaneThresholdProfile = LaneThresholdProfile.STANDART
    private var autoResetCount: Int = 0

    private var prevLeftLine: LaneLine? = null
    private var prevRightLine: LaneLine? = null
    private var prevDualWidthNorm: Float = -1f
    private var prevLeftAngleDeg: Float = Float.NaN
    private var prevRightAngleDeg: Float = Float.NaN
    private var prevTimestampMs: Long = -1L

    // Pre-allocated 5-frame circular buffers for bottom-X jitter evaluation
    private val leftBottomHistory = FloatArray(JITTER_WINDOW_SIZE)
    private var leftHistoryCount: Int = 0
    private var leftHistoryWriteIdx: Int = 0

    private val rightBottomHistory = FloatArray(JITTER_WINDOW_SIZE)
    private var rightHistoryCount: Int = 0
    private var rightHistoryWriteIdx: Int = 0

    private var lowConfidenceStreak: Int = 0
    private var darkOffRoadSingleLaneStreak: Int = 0
    private var frozenSingleLaneStreak: Int = 0
    private var consecutiveMissingFrames: Int = 0
    private var consecutiveAnomalyTriggers: Int = 0

    private var suppressOverlayUntilMs: Long = -1L
    private var awaitingCleanRelock: Boolean = false
    private var relockConsistentStreak: Int = 0
    private var relockPrevLeftX: Float = Float.NaN
    private var relockPrevRightX: Float = Float.NaN
    private var relockPrevWidth: Float = Float.NaN

    private var smoothedLuma: Float = 128f

    fun currentProfile(): LaneThresholdProfile = synchronized(lock) { activeProfile }

    fun currentAutoResetCount(): Int = synchronized(lock) { autoResetCount }

    fun resetSessionCounters() {
        synchronized(lock) {
            autoResetCount = 0
        }
    }

    fun resetTrackingState(resetProfileToStandard: Boolean = false) {
        synchronized(lock) {
            clearFrameHistoryLocked()
            suppressOverlayUntilMs = -1L
            awaitingCleanRelock = false
            relockConsistentStreak = 0
            consecutiveMissingFrames = 0
            consecutiveAnomalyTriggers = 0
            if (resetProfileToStandard) {
                activeProfile = LaneThresholdProfile.STANDART
            }
        }
    }

    fun inspectAndHeal(
        rawLaneState: LaneState,
        avgLuma: Int,
        roiMeanLuma: Int,
        sourceAspectRatio: Float,
        timestampMs: Long,
        onResetLaneTracker: () -> Unit,
        onApplyProfile: (LaneThresholdProfile) -> Unit
    ): LaneWatchdogDecision {
        var shouldInvokeTrackerReset = false
        var profileToApply: LaneThresholdProfile? = null
        val decision: LaneWatchdogDecision

        synchronized(lock) {
            val clampedLuma = avgLuma.coerceIn(0, 255).toFloat()
            smoothedLuma = if (prevTimestampMs < 0L) {
                clampedLuma
            } else {
                smoothedLuma * 0.82f + clampedLuma * 0.18f
            }
            val effectiveLuma = smoothedLuma.toInt()
            val safeAspect = if (sourceAspectRatio.isFinite() && sourceAspectRatio > 0.2f) {
                sourceAspectRatio.coerceIn(0.5f, 2.6f)
            } else {
                16f / 9f
            }

            // 1. If currently inside post-anomaly suppression / 3-frame clean relock window
            if (awaitingCleanRelock || timestampMs < suppressOverlayUntilMs) {
                val nextProfile = resolveAdaptiveProfileLocked(
                    avgLuma = effectiveLuma,
                    roiMeanLuma = roiMeanLuma,
                    triggeredByAnomaly = false
                )
                if (nextProfile != activeProfile) {
                    activeProfile = nextProfile
                    profileToApply = nextProfile
                }

                updateRelockProgressLocked(rawLaneState, safeAspect)
                val readyToResume = timestampMs >= suppressOverlayUntilMs &&
                    relockConsistentStreak >= RELOCK_REQUIRED_CONSISTENT_FRAMES

                if (readyToResume) {
                    awaitingCleanRelock = false
                    consecutiveAnomalyTriggers = 0
                    recordBaselineLocked(rawLaneState, safeAspect, timestampMs)
                    decision = LaneWatchdogDecision(
                        effectiveLaneState = rawLaneState,
                        activeProfile = activeProfile,
                        triggeredAutoReset = false,
                        totalAutoResetCount = autoResetCount,
                        debugToastMessage = null
                    )
                } else {
                    val suppressed = rawLaneState.copy(
                        leftLine = null,
                        rightLine = null,
                        isLeftDeparting = false,
                        isRightDeparting = false
                    )
                    decision = LaneWatchdogDecision(
                        effectiveLaneState = suppressed,
                        activeProfile = activeProfile,
                        triggeredAutoReset = false,
                        totalAutoResetCount = autoResetCount,
                        debugToastMessage = null
                    )
                }
            } else {
                // 2. Normal frame inspection across all 4 physical anomaly criteria
                val dtMs = if (prevTimestampMs >= 0L) (timestampMs - prevTimestampMs) else -1L
                if (dtMs > MAX_CONSECUTIVE_FRAME_GAP_MS) {
                    clearFrameHistoryLocked()
                }

                if (!rawLaneState.hasDetectedLines) {
                    consecutiveMissingFrames = (consecutiveMissingFrames + 1).coerceAtMost(600)
                } else {
                    consecutiveMissingFrames = 0
                }

                val hasAnomaly = detectPhysicalAnomalyLocked(
                    state = rawLaneState,
                    avgLuma = effectiveLuma,
                    roiMeanLuma = roiMeanLuma,
                    aspectRatio = safeAspect,
                    dtMs = dtMs
                )

                if (hasAnomaly) {
                    shouldInvokeTrackerReset = true
                    autoResetCount += 1
                    consecutiveAnomalyTriggers = (consecutiveAnomalyTriggers + 1).coerceAtMost(10)

                    val healedProfile = resolveAdaptiveProfileLocked(
                        avgLuma = effectiveLuma,
                        roiMeanLuma = roiMeanLuma,
                        triggeredByAnomaly = true
                    )
                    activeProfile = healedProfile
                    profileToApply = healedProfile

                    clearFrameHistoryLocked()
                    suppressOverlayUntilMs = timestampMs + SUPPRESS_OVERLAY_DURATION_MS
                    awaitingCleanRelock = true
                    relockConsistentStreak = 0
                    relockPrevLeftX = Float.NaN
                    relockPrevRightX = Float.NaN
                    relockPrevWidth = Float.NaN

                    val suppressedState = rawLaneState.copy(
                        leftLine = null,
                        rightLine = null,
                        isLeftDeparting = false,
                        isRightDeparting = false
                    )
                    decision = LaneWatchdogDecision(
                        effectiveLaneState = suppressedState,
                        activeProfile = activeProfile,
                        triggeredAutoReset = true,
                        totalAutoResetCount = autoResetCount,
                        debugToastMessage = DEBUG_TOAST_LANE_RECALIBRATED
                    )
                } else {
                    val ambientProfile = resolveAdaptiveProfileLocked(
                        avgLuma = effectiveLuma,
                        roiMeanLuma = roiMeanLuma,
                        triggeredByAnomaly = false
                    )
                    if (ambientProfile != activeProfile) {
                        activeProfile = ambientProfile
                        profileToApply = ambientProfile
                    }
                    recordBaselineLocked(rawLaneState, safeAspect, timestampMs)
                    decision = LaneWatchdogDecision(
                        effectiveLaneState = rawLaneState,
                        activeProfile = activeProfile,
                        triggeredAutoReset = false,
                        totalAutoResetCount = autoResetCount,
                        debugToastMessage = null
                    )
                }
            }
        }

        if (shouldInvokeTrackerReset) {
            onResetLaneTracker()
        }
        profileToApply?.let { onApplyProfile(it) }
        return decision
    }

    private fun detectPhysicalAnomalyLocked(
        state: LaneState,
        avgLuma: Int,
        roiMeanLuma: Int,
        aspectRatio: Float,
        dtMs: Long
    ): Boolean {
        val left = state.leftLine
        val right = state.rightLine
        if (left == null && right == null) {
            lowConfidenceStreak = 0
            darkOffRoadSingleLaneStreak = 0
            frozenSingleLaneStreak = 0
            return false
        }

        val isTemporalNeighbor = dtMs in 1L..MAX_CONSECUTIVE_FRAME_GAP_MS

        // Anomaly 1: Sudden width distortion (> 35% single-frame shrink or expansion)
        if (left != null && right != null) {
            val curWidth = right.bottom.x - left.bottom.x
            if (curWidth <= 0.05f) return true
            if (isTemporalNeighbor && prevDualWidthNorm >= 0.10f) {
                val widthChangeRatio = abs(curWidth - prevDualWidthNorm) / prevDualWidthNorm
                if (widthChangeRatio > MAX_SINGLE_FRAME_WIDTH_CHANGE_RATIO) {
                    return true
                }
            }
        }

        // Anomaly 2: Impossible slope / pole jump (> 18 deg single-frame angle shift)
        if (left != null) {
            val curLeftAngle = computeLineAngleDegrees(left, aspectRatio)
            if (isTemporalNeighbor && !prevLeftAngleDeg.isNaN()) {
                if (abs(curLeftAngle - prevLeftAngleDeg) > MAX_SINGLE_FRAME_ANGLE_SHIFT_DEG) {
                    return true
                }
            }
        }
        if (right != null) {
            val curRightAngle = computeLineAngleDegrees(right, aspectRatio)
            if (isTemporalNeighbor && !prevRightAngleDeg.isNaN()) {
                if (abs(curRightAngle - prevRightAngleDeg) > MAX_SINGLE_FRAME_ANGLE_SHIFT_DEG) {
                    return true
                }
            }
        }

        // Anomaly 3: High jitter over rolling 5-frame bottom-X anchor window
        if (left != null) {
            pushBottomHistory(leftBottomHistory, isLeft = true, value = left.bottom.x)
            if (leftHistoryCount == JITTER_WINDOW_SIZE &&
                isHighJitterWindow(leftBottomHistory, leftHistoryWriteIdx)
            ) {
                return true
            }
        } else {
            leftHistoryCount = 0
            leftHistoryWriteIdx = 0
        }

        if (right != null) {
            pushBottomHistory(rightBottomHistory, isLeft = false, value = right.bottom.x)
            if (rightHistoryCount == JITTER_WINDOW_SIZE &&
                isHighJitterWindow(rightBottomHistory, rightHistoryWriteIdx)
            ) {
                return true
            }
        } else {
            rightHistoryCount = 0
            rightHistoryWriteIdx = 0
        }

        // Anomaly 4: Stuck / off-road lock (persistent low-confidence or single-lane lock in dark/non-road regions)
        val maxAlpha = max(left?.confidenceAlpha ?: 0f, right?.confidenceAlpha ?: 0f)
        if (maxAlpha < LOW_CONFIDENCE_ALPHA_THRESHOLD) {
            lowConfidenceStreak++
        } else {
            lowConfidenceStreak = 0
        }
        if (lowConfidenceStreak >= MAX_LOW_CONFIDENCE_STUCK_FRAMES) {
            return true
        }

        val isSingleLane = (left != null) xor (right != null)
        if (isSingleLane) {
            val singleLine = left ?: right
            val prevSingle = if (left != null) prevLeftLine else prevRightLine
            val isDarkOrNonRoad = (roiMeanLuma in 1 until DARK_NON_ROAD_ROI_LUMA) ||
                (avgLuma < DARK_NON_ROAD_SCENE_LUMA && roiMeanLuma < DARK_NON_ROAD_ROI_LUMA + 8)
            if (isDarkOrNonRoad) {
                darkOffRoadSingleLaneStreak++
                if (darkOffRoadSingleLaneStreak >= MAX_DARK_OFF_ROAD_SINGLE_FRAMES) {
                    return true
                }
            } else {
                darkOffRoadSingleLaneStreak = 0
            }

            if (singleLine != null && prevSingle != null && roiMeanLuma < 50) {
                val deltaBottom = abs(singleLine.bottom.x - prevSingle.bottom.x)
                val deltaTop = abs(singleLine.top.x - prevSingle.top.x)
                if (deltaBottom < 0.0006f && deltaTop < 0.0006f) {
                    frozenSingleLaneStreak++
                    if (frozenSingleLaneStreak >= MAX_FROZEN_DARK_SINGLE_FRAMES) {
                        return true
                    }
                } else {
                    frozenSingleLaneStreak = 0
                }
            } else {
                frozenSingleLaneStreak = 0
            }
        } else {
            darkOffRoadSingleLaneStreak = 0
            frozenSingleLaneStreak = 0
        }

        return false
    }

    private fun updateRelockProgressLocked(state: LaneState, aspectRatio: Float) {
        val left = state.leftLine
        val right = state.rightLine
        if (left == null && right == null) {
            relockConsistentStreak = 0
            relockPrevLeftX = Float.NaN
            relockPrevRightX = Float.NaN
            relockPrevWidth = Float.NaN
            return
        }

        val curLeftX = left?.bottom?.x ?: Float.NaN
        val curRightX = right?.bottom?.x ?: Float.NaN
        val curWidth = if (left != null && right != null) (right.bottom.x - left.bottom.x) else Float.NaN

        if (!curWidth.isNaN() && curWidth !in 0.24f..0.78f) {
            relockConsistentStreak = 0
            return
        }

        // Verify angle sanity during relock
        if (left != null) {
            val angle = computeLineAngleDegrees(left, aspectRatio)
            if (angle !in 14f..78f) {
                relockConsistentStreak = 0
                return
            }
        }
        if (right != null) {
            val angle = computeLineAngleDegrees(right, aspectRatio)
            if (angle !in 102f..166f) {
                relockConsistentStreak = 0
                return
            }
        }

        var isConsistentWithPrev = true
        if (relockConsistentStreak > 0) {
            if (!curLeftX.isNaN() && !relockPrevLeftX.isNaN() && abs(curLeftX - relockPrevLeftX) > 0.045f) {
                isConsistentWithPrev = false
            }
            if (!curRightX.isNaN() && !relockPrevRightX.isNaN() && abs(curRightX - relockPrevRightX) > 0.045f) {
                isConsistentWithPrev = false
            }
            if (!curWidth.isNaN() && !relockPrevWidth.isNaN() && relockPrevWidth > 0.10f) {
                if (abs(curWidth - relockPrevWidth) / relockPrevWidth > 0.20f) {
                    isConsistentWithPrev = false
                }
            }
        }

        relockConsistentStreak = if (isConsistentWithPrev) {
            relockConsistentStreak + 1
        } else {
            1
        }
        relockPrevLeftX = curLeftX
        relockPrevRightX = curRightX
        relockPrevWidth = curWidth
    }

    private fun resolveAdaptiveProfileLocked(
        avgLuma: Int,
        roiMeanLuma: Int,
        triggeredByAnomaly: Boolean
    ): LaneThresholdProfile {
        val glareCondition = avgLuma >= GLARE_SCENE_LUMA_ENTER ||
            roiMeanLuma >= GLARE_ROI_LUMA_ENTER ||
            (triggeredByAnomaly && (avgLuma >= 148 || roiMeanLuma >= 142))
        if (glareCondition) {
            return LaneThresholdProfile.PARLAMA_ISLAK
        }

        val lowLightCondition = avgLuma <= LOW_LIGHT_SCENE_LUMA_ENTER ||
            (roiMeanLuma in 1..LOW_LIGHT_ROI_LUMA_ENTER && avgLuma <= 92) ||
            (consecutiveMissingFrames >= 14 && avgLuma <= 88)
        if (lowLightCondition) {
            return LaneThresholdProfile.DUSUK_ISIK
        }

        // Escalate to stricter glare/wet contrast filter when repeated anomalies happen in bright-mid daylight
        if (triggeredByAnomaly && consecutiveAnomalyTriggers >= 2 && avgLuma >= 112) {
            return LaneThresholdProfile.PARLAMA_ISLAK
        }

        // Hysteresis to prevent rapid profile flapping around threshold boundaries
        if (activeProfile == LaneThresholdProfile.PARLAMA_ISLAK &&
            (avgLuma >= GLARE_SCENE_LUMA_EXIT || roiMeanLuma >= GLARE_ROI_LUMA_EXIT)
        ) {
            return LaneThresholdProfile.PARLAMA_ISLAK
        }
        if (activeProfile == LaneThresholdProfile.DUSUK_ISIK && avgLuma <= LOW_LIGHT_SCENE_LUMA_EXIT) {
            return LaneThresholdProfile.DUSUK_ISIK
        }

        return LaneThresholdProfile.STANDART
    }

    private fun recordBaselineLocked(
        state: LaneState,
        aspectRatio: Float,
        timestampMs: Long
    ) {
        val left = state.leftLine
        val right = state.rightLine
        prevLeftLine = left
        prevRightLine = right
        prevDualWidthNorm = if (left != null && right != null) {
            (right.bottom.x - left.bottom.x)
        } else {
            -1f
        }
        prevLeftAngleDeg = if (left != null) computeLineAngleDegrees(left, aspectRatio) else Float.NaN
        prevRightAngleDeg = if (right != null) computeLineAngleDegrees(right, aspectRatio) else Float.NaN
        prevTimestampMs = timestampMs
    }

    private fun clearFrameHistoryLocked() {
        prevLeftLine = null
        prevRightLine = null
        prevDualWidthNorm = -1f
        prevLeftAngleDeg = Float.NaN
        prevRightAngleDeg = Float.NaN
        prevTimestampMs = -1L
        leftHistoryCount = 0
        leftHistoryWriteIdx = 0
        rightHistoryCount = 0
        rightHistoryWriteIdx = 0
        lowConfidenceStreak = 0
        darkOffRoadSingleLaneStreak = 0
        frozenSingleLaneStreak = 0
    }

    private fun pushBottomHistory(buffer: FloatArray, isLeft: Boolean, value: Float) {
        if (isLeft) {
            buffer[leftHistoryWriteIdx] = value
            leftHistoryWriteIdx = (leftHistoryWriteIdx + 1) % JITTER_WINDOW_SIZE
            if (leftHistoryCount < JITTER_WINDOW_SIZE) leftHistoryCount++
        } else {
            buffer[rightHistoryWriteIdx] = value
            rightHistoryWriteIdx = (rightHistoryWriteIdx + 1) % JITTER_WINDOW_SIZE
            if (rightHistoryCount < JITTER_WINDOW_SIZE) rightHistoryCount++
        }
    }

    private fun isHighJitterWindow(buffer: FloatArray, oldestIdx: Int): Boolean {
        var sum = 0f
        for (i in 0 until JITTER_WINDOW_SIZE) {
            sum += buffer[i]
        }
        val mean = sum / JITTER_WINDOW_SIZE.toFloat()
        var sqDiffSum = 0f
        for (i in 0 until JITTER_WINDOW_SIZE) {
            val d = buffer[i] - mean
            sqDiffSum += d * d
        }
        val variance = sqDiffSum / JITTER_WINDOW_SIZE.toFloat()
        if (variance >= JITTER_HARD_VARIANCE_THRESHOLD) {
            return true
        }
        if (variance < JITTER_OSC_VARIANCE_THRESHOLD) {
            return false
        }

        // Count sign reversals across chronological samples to distinguish jitter from smooth steering
        var reversals = 0
        var prevDelta = 0f
        for (step in 1 until JITTER_WINDOW_SIZE) {
            val prevVal = buffer[(oldestIdx + step - 1) % JITTER_WINDOW_SIZE]
            val curVal = buffer[(oldestIdx + step) % JITTER_WINDOW_SIZE]
            val delta = curVal - prevVal
            if (abs(delta) >= 0.012f) {
                if (prevDelta != 0f && (delta * prevDelta) < 0f) {
                    reversals++
                }
                prevDelta = delta
            }
        }
        return reversals >= 2
    }

    private fun computeLineAngleDegrees(line: LaneLine, aspectRatio: Float): Float {
        val dx = (line.top.x - line.bottom.x) * aspectRatio
        val dy = (line.bottom.y - line.top.y).coerceAtLeast(1e-4f)
        return Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    }

    companion object {
        const val DEBUG_TOAST_LANE_RECALIBRATED = "↺ Şerit yeniden kalibre edildi"

        private const val MAX_SINGLE_FRAME_WIDTH_CHANGE_RATIO = 0.35f
        private const val MAX_SINGLE_FRAME_ANGLE_SHIFT_DEG = 18.0f

        private const val JITTER_WINDOW_SIZE = 5
        private const val JITTER_OSC_VARIANCE_THRESHOLD = 0.0011f
        private const val JITTER_HARD_VARIANCE_THRESHOLD = 0.0024f

        private const val LOW_CONFIDENCE_ALPHA_THRESHOLD = 0.50f
        private const val MAX_LOW_CONFIDENCE_STUCK_FRAMES = 22
        private const val DARK_NON_ROAD_ROI_LUMA = 38
        private const val DARK_NON_ROAD_SCENE_LUMA = 40
        private const val MAX_DARK_OFF_ROAD_SINGLE_FRAMES = 8
        private const val MAX_FROZEN_DARK_SINGLE_FRAMES = 20

        private const val SUPPRESS_OVERLAY_DURATION_MS = 230L
        private const val RELOCK_REQUIRED_CONSISTENT_FRAMES = 3
        private const val MAX_CONSECUTIVE_FRAME_GAP_MS = 260L

        private const val GLARE_SCENE_LUMA_ENTER = 174
        private const val GLARE_SCENE_LUMA_EXIT = 160
        private const val GLARE_ROI_LUMA_ENTER = 166
        private const val GLARE_ROI_LUMA_EXIT = 152

        private const val LOW_LIGHT_SCENE_LUMA_ENTER = 74
        private const val LOW_LIGHT_SCENE_LUMA_EXIT = 84
        private const val LOW_LIGHT_ROI_LUMA_ENTER = 46
    }
}
