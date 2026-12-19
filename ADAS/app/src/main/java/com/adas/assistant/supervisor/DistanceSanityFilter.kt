package com.adas.assistant.supervisor

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.vision.vehicle.DistanceEstimator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class DistanceSanityOutcome(
    val sanitizedVehicles: List<DetectedVehicle>,
    val nearestEgoVehicle: DetectedVehicle?,
    val isFcwDangerConfirmed: Boolean,
    val totalSuppressedFalseAlarms: Int
)

/**
 * Rolling 5-frame ego-lane lead-vehicle distance sanity filter (< 0.02 ms/frame):
 * - Rejects physically impossible single-frame downward distance spikes
 *   (e.g., 18.0 m -> 5.5 m in ~33 ms -> 17.5 m) as transient detection outliers.
 * - Requires >= 2 consecutive consistent vehicle-inference frames inside the dynamic FCW
 *   danger threshold before triggering the burgundy FCW banner and audio alert, while
 *   confirming genuine hard braking or sudden cut-ins immediately on the 2nd consistent frame.
 */
class DistanceSanityFilter {

    private val lock = Any()

    private val rollingDistances = FloatArray(HISTORY_WINDOW_SIZE)
    private val scratchSort = FloatArray(HISTORY_WINDOW_SIZE)
    private var historyCount: Int = 0
    private var historyWriteIdx: Int = 0
    private var lastSampleTimestampMs: Long = -1L
    private var lastProcessedInferenceSeq: Long = -1L

    private var pendingSpikeDistanceMeters: Float = Float.NaN
    private var pendingSpikeHadDangerRisk: Boolean = false

    private var consecutiveDangerFrames: Int = 0
    private var lastDangerDistanceMeters: Float = Float.NaN
    private var pendingUnconfirmedDanger: Boolean = false

    private var cachedSanitizedDistanceMeters: Float = Float.NaN
    private var cachedDangerConfirmed: Boolean = false

    private var suppressedFalseAlarmCount: Int = 0

    fun currentSuppressedCount(): Int = synchronized(lock) { suppressedFalseAlarmCount }

    fun resetSessionCounters() {
        synchronized(lock) {
            suppressedFalseAlarmCount = 0
        }
    }

    fun incrementSuppressedFalseAlarm() {
        synchronized(lock) {
            suppressedFalseAlarmCount += 1
        }
    }

    fun resetTrackingState() {
        synchronized(lock) {
            clearTrackingLocked()
        }
    }

    fun evaluate(
        classifiedVehicles: List<DetectedVehicle>,
        speedKmh: Int,
        vehicleInferenceSeq: Long,
        timestampMs: Long
    ): DistanceSanityOutcome {
        synchronized(lock) {
            if (classifiedVehicles.isEmpty()) {
                val isNewSeq = vehicleInferenceSeq <= 0L || vehicleInferenceSeq != lastProcessedInferenceSeq
                if (isNewSeq && (timestampMs - lastSampleTimestampMs) > LEAD_LOST_RESET_MS) {
                    if (pendingSpikeHadDangerRisk || pendingUnconfirmedDanger) {
                        suppressedFalseAlarmCount += 1
                    }
                    clearTrackingLocked()
                }
                if (isNewSeq && vehicleInferenceSeq > 0L) {
                    lastProcessedInferenceSeq = vehicleInferenceSeq
                }
                return DistanceSanityOutcome(
                    sanitizedVehicles = emptyList(),
                    nearestEgoVehicle = null,
                    isFcwDangerConfirmed = false,
                    totalSuppressedFalseAlarms = suppressedFalseAlarmCount
                )
            }

            var nearestIdx = -1
            var nearestRawDist = Float.POSITIVE_INFINITY
            for (i in classifiedVehicles.indices) {
                val v = classifiedVehicles[i]
                if (v.isInEgoCorridor && v.distanceMeters < nearestRawDist) {
                    nearestRawDist = v.distanceMeters
                    nearestIdx = i
                }
            }

            if (nearestIdx < 0) {
                val isNewSeq = vehicleInferenceSeq <= 0L || vehicleInferenceSeq != lastProcessedInferenceSeq
                if (isNewSeq) {
                    if (pendingSpikeHadDangerRisk || pendingUnconfirmedDanger) {
                        suppressedFalseAlarmCount += 1
                    }
                    pendingSpikeDistanceMeters = Float.NaN
                    pendingSpikeHadDangerRisk = false
                    pendingUnconfirmedDanger = false
                    consecutiveDangerFrames = 0
                    lastDangerDistanceMeters = Float.NaN
                    cachedDangerConfirmed = false
                    if ((timestampMs - lastSampleTimestampMs) > LEAD_LOST_RESET_MS) {
                        historyCount = 0
                        historyWriteIdx = 0
                        cachedSanitizedDistanceMeters = Float.NaN
                    }
                    if (vehicleInferenceSeq > 0L) {
                        lastProcessedInferenceSeq = vehicleInferenceSeq
                    }
                }
                return DistanceSanityOutcome(
                    sanitizedVehicles = classifiedVehicles,
                    nearestEgoVehicle = null,
                    isFcwDangerConfirmed = false,
                    totalSuppressedFalseAlarms = suppressedFalseAlarmCount
                )
            }

            val rawLead = classifiedVehicles[nearestIdx]
            val rawDist = rawLead.distanceMeters
            val dangerThreshold = DistanceEstimator.computeMinSafeDistanceMeters(speedKmh)

            val isNewVehicleFrame = when {
                vehicleInferenceSeq > 0L -> vehicleInferenceSeq != lastProcessedInferenceSeq
                else -> timestampMs != lastSampleTimestampMs
            }

            if (isNewVehicleFrame) {
                if (vehicleInferenceSeq > 0L) {
                    lastProcessedInferenceSeq = vehicleInferenceSeq
                }
                stepNewVehicleFrameLocked(
                    rawDist = rawDist,
                    dangerThreshold = dangerThreshold,
                    timestampMs = timestampMs
                )
            } else {
                // Speed slider or GPS changed between two vehicle inferences: re-evaluate dynamic threshold
                // against already-confirmed consecutive state without double-counting the same vehicle frame.
                val effectiveDist = if (cachedSanitizedDistanceMeters.isNaN()) rawDist else cachedSanitizedDistanceMeters
                if (effectiveDist >= dangerThreshold) {
                    cachedDangerConfirmed = false
                } else if (consecutiveDangerFrames >= REQUIRED_CONSECUTIVE_DANGER_FRAMES) {
                    cachedDangerConfirmed = true
                }
            }

            val finalLeadDist = if (cachedSanitizedDistanceMeters.isNaN()) {
                rawDist
            } else {
                ((cachedSanitizedDistanceMeters * 10f).roundToInt() / 10f).coerceAtLeast(0.5f)
            }
            val finalDangerConfirmed = cachedDangerConfirmed && finalLeadDist < dangerThreshold

            val rezonedZone = DistanceEstimator.classifyDynamicZone(finalLeadDist, speedKmh)
            val safeLeadZone = if (rezonedZone == DistanceZone.DANGER && !finalDangerConfirmed) {
                DistanceZone.CAUTION
            } else {
                rezonedZone
            }

            val updatedLead = rawLead.copy(
                distanceMeters = finalLeadDist,
                zone = safeLeadZone
            )

            val updatedList = ArrayList<DetectedVehicle>(classifiedVehicles.size)
            for (i in classifiedVehicles.indices) {
                val item = classifiedVehicles[i]
                if (i == nearestIdx) {
                    updatedList.add(updatedLead)
                } else if (item.isInEgoCorridor && item.zone == DistanceZone.DANGER && !finalDangerConfirmed) {
                    updatedList.add(item.copy(zone = DistanceZone.CAUTION))
                } else {
                    updatedList.add(item)
                }
            }

            return DistanceSanityOutcome(
                sanitizedVehicles = updatedList,
                nearestEgoVehicle = updatedLead,
                isFcwDangerConfirmed = finalDangerConfirmed && updatedLead.zone == DistanceZone.DANGER,
                totalSuppressedFalseAlarms = suppressedFalseAlarmCount
            )
        }
    }

    private fun stepNewVehicleFrameLocked(
        rawDist: Float,
        dangerThreshold: Float,
        timestampMs: Long
    ) {
        val dtMs = if (lastSampleTimestampMs >= 0L) {
            (timestampMs - lastSampleTimestampMs).coerceAtLeast(1L)
        } else {
            -1L
        }

        if (dtMs > LEAD_LOST_RESET_MS) {
            historyCount = 0
            historyWriteIdx = 0
            pendingSpikeDistanceMeters = Float.NaN
            pendingSpikeHadDangerRisk = false
            consecutiveDangerFrames = 0
            lastDangerDistanceMeters = Float.NaN
            pendingUnconfirmedDanger = false
        }

        var acceptedDistance = rawDist
        var frameSuppressedAsSpike = false

        if (!pendingSpikeDistanceMeters.isNaN()) {
            val prevSpike = pendingSpikeDistanceMeters
            val consistentWithPendingCutIn =
                abs(rawDist - prevSpike) <= max(3.5f, prevSpike * 0.32f)
            if (consistentWithPendingCutIn) {
                // 2nd consistent frame confirms a genuine sudden cut-in or hard-braking approach!
                historyCount = 0
                historyWriteIdx = 0
                pushHistoryLocked(prevSpike)
                pushHistoryLocked(rawDist)
                acceptedDistance = rawDist
                if (prevSpike < dangerThreshold && rawDist < dangerThreshold) {
                    consecutiveDangerFrames = REQUIRED_CONSECUTIVE_DANGER_FRAMES
                    lastDangerDistanceMeters = rawDist
                    pendingUnconfirmedDanger = false
                }
            } else {
                // Single-frame transient spike reverted (e.g., 18.0 m -> 5.5 m -> 17.5 m): suppress & count!
                suppressedFalseAlarmCount += 1
                acceptedDistance = rawDist
                pushHistoryLocked(rawDist)
            }
            pendingSpikeDistanceMeters = Float.NaN
            pendingSpikeHadDangerRisk = false
        } else if (historyCount >= 1 && dtMs in 1L..MAX_SPIKE_CHECK_DT_MS) {
            val medianPrev = computeRollingMedianLocked()
            val maxPhysicallyPlausibleDrop = max(
                MIN_SINGLE_FRAME_DROP_ALLOWANCE_M,
                (dtMs.toFloat() / 1000f) * MAX_CLOSING_SPEED_MPS
            )
            val dropMeters = medianPrev - rawDist
            val isImpossibleSingleFrameSpike =
                dropMeters > maxPhysicallyPlausibleDrop && rawDist < (medianPrev * 0.62f)

            if (isImpossibleSingleFrameSpike) {
                // Hold stable median for 1 frame while waiting to see if next frame confirms a cut-in
                pendingSpikeDistanceMeters = rawDist
                pendingSpikeHadDangerRisk = rawDist < dangerThreshold
                acceptedDistance = medianPrev
                frameSuppressedAsSpike = true
            } else {
                pushHistoryLocked(rawDist)
            }
        } else {
            pushHistoryLocked(rawDist)
        }

        lastSampleTimestampMs = timestampMs
        cachedSanitizedDistanceMeters = acceptedDistance

        // Enforce >= 2 consecutive consistent frames inside dynamic FCW danger threshold
        if (!frameSuppressedAsSpike && acceptedDistance < dangerThreshold) {
            val isConsistentWithPrevDanger = lastDangerDistanceMeters.isNaN() ||
                abs(acceptedDistance - lastDangerDistanceMeters) <= max(4.0f, acceptedDistance * 0.35f)
            if (isConsistentWithPrevDanger) {
                consecutiveDangerFrames += 1
            } else {
                consecutiveDangerFrames = 1
            }
            lastDangerDistanceMeters = acceptedDistance

            if (consecutiveDangerFrames >= REQUIRED_CONSECUTIVE_DANGER_FRAMES) {
                cachedDangerConfirmed = true
                pendingUnconfirmedDanger = false
            } else {
                cachedDangerConfirmed = false
                pendingUnconfirmedDanger = true
            }
        } else if (!frameSuppressedAsSpike) {
            if (pendingUnconfirmedDanger && consecutiveDangerFrames in 1 until REQUIRED_CONSECUTIVE_DANGER_FRAMES) {
                // Exited danger after only 1 transient frame: count suppressed false FCW alarm
                suppressedFalseAlarmCount += 1
            }
            consecutiveDangerFrames = 0
            lastDangerDistanceMeters = Float.NaN
            pendingUnconfirmedDanger = false
            cachedDangerConfirmed = false
        }
    }

    private fun pushHistoryLocked(distanceMeters: Float) {
        rollingDistances[historyWriteIdx] = distanceMeters
        historyWriteIdx = (historyWriteIdx + 1) % HISTORY_WINDOW_SIZE
        if (historyCount < HISTORY_WINDOW_SIZE) {
            historyCount++
        }
    }

    private fun computeRollingMedianLocked(): Float {
        val count = historyCount
        if (count <= 0) return Float.NaN
        if (count == 1) return rollingDistances[0]
        for (i in 0 until count) {
            scratchSort[i] = rollingDistances[i]
        }
        // Tiny insertion sort over <= 5 floats (zero allocations)
        for (i in 1 until count) {
            val key = scratchSort[i]
            var j = i - 1
            while (j >= 0 && scratchSort[j] > key) {
                scratchSort[j + 1] = scratchSort[j]
                j--
            }
            scratchSort[j + 1] = key
        }
        val mid = count / 2
        return if (count % 2 == 1) {
            scratchSort[mid]
        } else {
            0.5f * (scratchSort[mid - 1] + scratchSort[mid])
        }
    }

    private fun clearTrackingLocked() {
        historyCount = 0
        historyWriteIdx = 0
        lastSampleTimestampMs = -1L
        lastProcessedInferenceSeq = -1L
        pendingSpikeDistanceMeters = Float.NaN
        pendingSpikeHadDangerRisk = false
        consecutiveDangerFrames = 0
        lastDangerDistanceMeters = Float.NaN
        pendingUnconfirmedDanger = false
        cachedSanitizedDistanceMeters = Float.NaN
        cachedDangerConfirmed = false
    }

    companion object {
        private const val HISTORY_WINDOW_SIZE = 5
        private const val REQUIRED_CONSECUTIVE_DANGER_FRAMES = 2
        private const val MIN_SINGLE_FRAME_DROP_ALLOWANCE_M = 4.5f
        private const val MAX_CLOSING_SPEED_MPS = 52.0f // ~187 km/h relative closing cap
        private const val MAX_SPIKE_CHECK_DT_MS = 320L
        private const val LEAD_LOST_RESET_MS = 950L
    }
}
