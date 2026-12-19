package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.NormalizedRect
import kotlin.math.abs

/**
 * Time-based short-term vehicle persistence tracker (V1.7):
 * - Matches vehicles class-agnostically across frames so single-frame CAR/TRUCK/BUS flickers
 *   never spawn stacked duplicate ghost boxes on the same vehicle.
 * - Applies a 7-frame confidence-weighted majority vote (with passenger-car aspect sanity prior)
 *   to keep vehicle class labels stable in adjacent lanes.
 * - Retains ego-corridor ahead vehicles for at least 850 ms across rain/low-light flicker.
 */
class VehiclePersistenceTracker(
    private val egoHoldDurationMs: Long = 850L,
    private val sideHoldDurationMs: Long = 450L,
    private val smoothingAlpha: Float = 0.55f,
    private val classVoteWindowSize: Int = 7
) {
    private data class ClassVote(
        val label: String,
        val weight: Float
    )

    private class TrackedEntry(
        var vehicle: DetectedVehicle,
        var lastSeenMs: Long,
        val votes: ArrayDeque<ClassVote> = ArrayDeque()
    )

    private val tracked = mutableListOf<TrackedEntry>()

    @Synchronized
    fun onDetectionsUpdated(
        freshDetections: List<DetectedVehicle>,
        timestampMs: Long
    ): List<DetectedVehicle> {
        val plausibleFresh = freshDetections.filter {
            VehicleDetector.isPlausibleVehicleBox(it.normalizedBox)
        }
        val deduplicatedFresh = VehicleDetector.applyClassAgnosticNms(
            candidates = plausibleFresh,
            iouThreshold = VehicleDetector.CLASS_AGNOSTIC_NMS_IOU_THRESHOLD
        )

        val matchedTrackIndices = HashSet<Int>()
        val candidatesOut = mutableListOf<TrackedEntry>()

        for (fresh in deduplicatedFresh) {
            val matchIndex = findBestMatchIndex(fresh, matchedTrackIndices)
            if (matchIndex >= 0) {
                matchedTrackIndices.add(matchIndex)
                val existingEntry = tracked[matchIndex]
                appendClassVote(existingEntry.votes, fresh)
                val stableLabel = resolveMajorityClass(existingEntry.votes, existingEntry.vehicle.label)
                val smoothed = smoothVehicle(existingEntry.vehicle, fresh, stableLabel)
                existingEntry.vehicle = smoothed
                existingEntry.lastSeenMs = timestampMs
                candidatesOut.add(existingEntry)
            } else {
                val newVotes = ArrayDeque<ClassVote>()
                appendClassVote(newVotes, fresh)
                val initialLabel = resolveMajorityClass(newVotes, fresh.label)
                val adjustedInitial = adjustVehicleForLabel(fresh, initialLabel)
                candidatesOut.add(
                    TrackedEntry(
                        vehicle = adjustedInitial,
                        lastSeenMs = timestampMs,
                        votes = newVotes
                    )
                )
            }
        }

        // Retain unmatched vehicles strictly based on elapsed milliseconds unless overlapping a fresh box
        for (i in tracked.indices) {
            if (i in matchedTrackIndices) continue
            val entry = tracked[i]
            val ageMs = timestampMs - entry.lastSeenMs
            val holdLimit = if (isCenterEgoBox(entry.vehicle.normalizedBox)) {
                egoHoldDurationMs
            } else {
                sideHoldDurationMs
            }
            if (ageMs in 0..holdLimit) {
                val overlapsFresh = candidatesOut.any { active ->
                    VehicleDetector.computeIoU(entry.vehicle.normalizedBox, active.vehicle.normalizedBox) >
                        VehicleDetector.CLASS_AGNOSTIC_NMS_IOU_THRESHOLD ||
                        VehicleDetector.computeMinAreaContainment(
                            entry.vehicle.normalizedBox,
                            active.vehicle.normalizedBox
                        ) > VehicleDetector.NESTED_CONTAINMENT_THRESHOLD
                }
                if (!overlapsFresh) {
                    candidatesOut.add(entry)
                }
            }
        }

        tracked.clear()
        tracked.addAll(deduplicateTrackedEntries(candidatesOut))
        return tracked.map { it.vehicle }.sortedBy { it.distanceMeters }
    }

    @Synchronized
    fun onHudFrameTick(timestampMs: Long): List<DetectedVehicle> {
        if (tracked.isEmpty()) return emptyList()
        val iterator = tracked.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val ageMs = timestampMs - entry.lastSeenMs
            val holdLimit = if (isCenterEgoBox(entry.vehicle.normalizedBox)) {
                egoHoldDurationMs
            } else {
                sideHoldDurationMs
            }
            if (ageMs > holdLimit) {
                iterator.remove()
            }
        }
        return tracked.map { it.vehicle }.sortedBy { it.distanceMeters }
    }

    @Synchronized
    fun reset() {
        tracked.clear()
    }

    private fun appendClassVote(votes: ArrayDeque<ClassVote>, detection: DetectedVehicle) {
        val rawLabel = detection.label.lowercase()
        val box = detection.normalizedBox
        val isSideCorridor = !isCenterEgoBox(box)
        val aspect = if (box.height > 0.005f) box.width / box.height else 1.0f

        // Passenger-car aspect prior: compact/wide boxes in side lanes with weak truck/bus scores
        // are down-weighted so sedans don't randomly jump to KAMYON / OTOBÜS.
        val isCompactCarProportion = box.height < 0.23f && aspect >= 1.02f
        val weightMultiplier = if ((rawLabel == "truck" || rawLabel == "bus") &&
            (isSideCorridor || isCompactCarProportion) &&
            detection.confidence < 0.64f
        ) {
            0.58f
        } else {
            1.0f
        }

        val weight = (detection.confidence.coerceIn(0.25f, 1.0f)) * weightMultiplier
        if (votes.size >= classVoteWindowSize.coerceAtLeast(1)) {
            votes.removeFirst()
        }
        votes.addLast(ClassVote(label = rawLabel, weight = weight))
    }

    private fun resolveMajorityClass(votes: ArrayDeque<ClassVote>, fallbackLabel: String): String {
        if (votes.isEmpty()) return fallbackLabel.lowercase()
        val totals = HashMap<String, Float>(4)
        for (vote in votes) {
            totals[vote.label] = (totals[vote.label] ?: 0f) + vote.weight
        }

        var bestLabel = fallbackLabel.lowercase()
        var bestScore = -1f
        for ((label, score) in totals) {
            if (score > bestScore) {
                bestScore = score
                bestLabel = label
            }
        }

        // Hysteresis: keep previous stable class (especially "car") on near-ties
        val prevLower = fallbackLabel.lowercase()
        val prevScore = totals[prevLower] ?: 0f
        if (prevLower != bestLabel && prevScore >= bestScore * 0.88f) {
            return prevLower
        }
        val carScore = totals["car"] ?: 0f
        if (bestLabel != "car" && carScore >= bestScore * 0.85f) {
            return "car"
        }
        return bestLabel
    }

    private fun isCenterEgoBox(box: NormalizedRect): Boolean {
        val cx = (box.left + box.right) * 0.5f
        return cx in 0.35f..0.65f
    }

    private fun findBestMatchIndex(
        candidate: DetectedVehicle,
        alreadyMatched: Set<Int>
    ): Int {
        var bestIdx = -1
        var bestScore = 0f
        for (i in tracked.indices) {
            if (i in alreadyMatched) continue
            val existing = tracked[i].vehicle

            val iou = VehicleDetector.computeIoU(existing.normalizedBox, candidate.normalizedBox)
            val centerDx = abs(centerX(existing.normalizedBox) - centerX(candidate.normalizedBox))
            val centerDy = abs(centerY(existing.normalizedBox) - centerY(candidate.normalizedBox))
            if (iou >= 0.20f || (centerDx <= 0.13f && centerDy <= 0.13f)) {
                val labelBonus = if (existing.label == candidate.label) 0.05f else 0f
                val score = iou + (0.26f - centerDx - centerDy).coerceAtLeast(0f) + labelBonus
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
        }
        return bestIdx
    }

    private fun smoothVehicle(
        prev: DetectedVehicle,
        fresh: DetectedVehicle,
        stableLabel: String
    ): DetectedVehicle {
        val adjustedFresh = adjustVehicleForLabel(fresh, stableLabel)
        val a = smoothingAlpha
        val pBox = prev.normalizedBox
        val fBox = adjustedFresh.normalizedBox
        val smoothedBox = NormalizedRect(
            left = a * fBox.left + (1f - a) * pBox.left,
            top = a * fBox.top + (1f - a) * pBox.top,
            right = a * fBox.right + (1f - a) * pBox.right,
            bottom = a * fBox.bottom + (1f - a) * pBox.bottom
        )
        val smoothedDist = a * adjustedFresh.distanceMeters + (1f - a) * prev.distanceMeters
        return adjustedFresh.copy(
            normalizedBox = smoothedBox,
            distanceMeters = (smoothedDist * 10f).toInt() / 10f
        )
    }

    private fun adjustVehicleForLabel(
        vehicle: DetectedVehicle,
        targetLabel: String
    ): DetectedVehicle {
        val currentLower = vehicle.label.lowercase()
        val targetLower = targetLabel.lowercase()
        if (currentLower == targetLower) return vehicle

        val classHeights = DistanceCalibrationConfig.DEFAULT_CLASS_HEIGHTS_METERS
        val srcH = classHeights[currentLower] ?: DistanceCalibrationConfig.DEFAULT_CAR_HEIGHT_METERS
        val dstH = classHeights[targetLower] ?: DistanceCalibrationConfig.DEFAULT_CAR_HEIGHT_METERS
        val scaledDistance = ((vehicle.distanceMeters * (dstH / srcH)) * 10f).toInt() / 10f

        return vehicle.copy(
            label = targetLower,
            displayLabel = VehicleDetector.toTurkishLabel(targetLower),
            distanceMeters = scaledDistance.coerceIn(0.5f, DistanceCalibrationConfig.MAX_DISTANCE_METERS)
        )
    }

    private fun deduplicateTrackedEntries(entries: List<TrackedEntry>): List<TrackedEntry> {
        if (entries.size <= 1) return entries
        val sorted = entries.sortedWith(
            compareByDescending<TrackedEntry> { it.lastSeenMs }
                .thenByDescending { it.vehicle.confidence }
        )
        val kept = ArrayList<TrackedEntry>(sorted.size)
        for (entry in sorted) {
            if (!VehicleDetector.isPlausibleVehicleBox(entry.vehicle.normalizedBox)) continue
            val overlaps = kept.any { existing ->
                VehicleDetector.computeIoU(entry.vehicle.normalizedBox, existing.vehicle.normalizedBox) >
                    VehicleDetector.CLASS_AGNOSTIC_NMS_IOU_THRESHOLD ||
                    VehicleDetector.computeMinAreaContainment(
                        entry.vehicle.normalizedBox,
                        existing.vehicle.normalizedBox
                    ) > VehicleDetector.NESTED_CONTAINMENT_THRESHOLD
            }
            if (!overlaps) {
                kept.add(entry)
            }
        }
        return kept
    }

    private fun centerX(r: NormalizedRect): Float = (r.left + r.right) * 0.5f
    private fun centerY(r: NormalizedRect): Float = (r.top + r.bottom) * 0.5f
}
