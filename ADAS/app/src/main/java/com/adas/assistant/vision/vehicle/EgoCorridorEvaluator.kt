package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import kotlin.math.abs

/**
 * Classifies detected vehicles into ego driving corridor vs. adjacent lanes.
 * Only vehicles whose center lies strictly inside the center 38%..62% corridor
 * (and active lane bounds if present) may turn red or trigger Forward Collision Warning.
 */
object EgoCorridorEvaluator {

    private const val EGO_CENTER_MIN_X = 0.38f
    private const val EGO_CENTER_MAX_X = 0.62f
    private const val LANE_CORRIDOR_INSET = 0.015f

    fun applyCorridorClassification(
        vehicles: List<DetectedVehicle>,
        laneState: LaneState
    ): List<DetectedVehicle> {
        if (vehicles.isEmpty()) return emptyList()
        return vehicles.map { vehicle ->
            val inEgo = isInEgoCorridor(vehicle, laneState)
            val safeZone = if (!inEgo && vehicle.zone == DistanceZone.DANGER) {
                DistanceZone.CAUTION
            } else {
                vehicle.zone
            }
            vehicle.copy(
                isInEgoCorridor = inEgo,
                zone = safeZone
            )
        }
    }

    fun isInEgoCorridor(
        vehicle: DetectedVehicle,
        laneState: LaneState
    ): Boolean {
        val box = vehicle.normalizedBox
        val centerX = (box.left + box.right) * 0.5f
        val centerShift = (laneState.calibratedCenterX - 0.50f).coerceIn(-0.10f, 0.10f)
        val minCenterBand = EGO_CENTER_MIN_X + centerShift
        val maxCenterBand = EGO_CENTER_MAX_X + centerShift

        // Strict center band rule (shifted by learned camera mount offset): adjacent lanes never trigger FCW
        if (centerX !in minCenterBand..maxCenterBand) {
            return false
        }

        val leftLine = laneState.leftLine
        val rightLine = laneState.rightLine
        if (leftLine != null && rightLine != null) {
            val evalY = box.bottom.coerceIn(leftLine.top.y, leftLine.bottom.y)
            val leftBound = interpolateLineX(leftLine, evalY)
            val rightBound = interpolateLineX(rightLine, evalY)
            val laneWidth = rightBound - leftBound
            if (laneWidth in 0.25f..0.85f) {
                val minX = leftBound + LANE_CORRIDOR_INSET
                val maxX = rightBound - LANE_CORRIDOR_INSET
                if (minX < maxX) {
                    return centerX in minX..maxX
                }
            }
        }

        return true
    }

    private fun interpolateLineX(line: LaneLine, targetY: Float): Float {
        val dy = line.bottom.y - line.top.y
        if (abs(dy) < 0.002f) return line.bottom.x
        val t = ((targetY - line.top.y) / dy).coerceIn(0f, 1f)
        return line.top.x + t * (line.bottom.x - line.top.x)
    }
}
