package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DistanceZone
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Kalibrasyon Sabitleri (Triangle Similarity - Üçgen Benzerliği) + Hıza Bağlı Dinamik FCW Mesafesi
 */
data class DistanceCalibrationConfig(
    val focalLengthFactor: Float = DEFAULT_FOCAL_LENGTH_FACTOR,
    val defaultVehicleHeightMeters: Float = DEFAULT_CAR_HEIGHT_METERS,
    val classHeightsMeters: Map<String, Float> = DEFAULT_CLASS_HEIGHTS_METERS,
    val dangerThresholdMeters: Float = DANGER_THRESHOLD_METERS,
    val cautionThresholdMeters: Float = CAUTION_THRESHOLD_METERS,
    val minBoxHeightPx: Float = MIN_BOX_HEIGHT_PX,
    val maxEstimatedDistanceMeters: Float = MAX_DISTANCE_METERS
) {
    companion object {
        const val DEFAULT_FOCAL_LENGTH_FACTOR = 1.15f
        const val DEFAULT_CAR_HEIGHT_METERS = 1.50f
        const val DANGER_THRESHOLD_METERS = 15.0f
        const val CAUTION_THRESHOLD_METERS = 30.0f
        const val MIN_BOX_HEIGHT_PX = 10.0f
        const val MAX_DISTANCE_METERS = 120.0f

        val DEFAULT_CLASS_HEIGHTS_METERS: Map<String, Float> = mapOf(
            "car" to 1.50f,
            "motorcycle" to 1.25f,
            "truck" to 3.00f,
            "bus" to 3.20f
        )
    }
}

class DistanceEstimator(
    private val config: DistanceCalibrationConfig = DistanceCalibrationConfig()
) {

    fun estimateDistanceMeters(
        vehicleLabel: String,
        boxHeightPx: Float,
        imageHeightPx: Int
    ): Float {
        if (imageHeightPx <= 0 || !boxHeightPx.isFinite()) {
            return config.maxEstimatedDistanceMeters
        }

        val safeBoxHeight = boxHeightPx.coerceAtLeast(config.minBoxHeightPx)
        val realHeightMeters = config.classHeightsMeters[vehicleLabel.lowercase()]
            ?: config.defaultVehicleHeightMeters
        val focalLengthPx = config.focalLengthFactor * imageHeightPx.toFloat()

        val rawMeters = (realHeightMeters * focalLengthPx) / safeBoxHeight
        val clamped = rawMeters.coerceIn(0.5f, config.maxEstimatedDistanceMeters)
        return (clamped * 10f).roundToInt() / 10f
    }

    fun classifyZone(distanceMeters: Float): DistanceZone {
        return when {
            distanceMeters < config.dangerThresholdMeters -> DistanceZone.DANGER
            distanceMeters <= config.cautionThresholdMeters -> DistanceZone.CAUTION
            else -> DistanceZone.SAFE
        }
    }

    companion object {
        private const val MIN_SAFE_FOLLOWING_METERS = 12.0f
        private const val SAFE_HEADWAY_SECONDS = 1.4f
        private const val CAUTION_HEADWAY_MULTIPLIER = 1.65f
        private const val MIN_CAUTION_FOLLOWING_METERS = 24.0f

        /**
         * Dynamic speed-dependent safe following distance:
         *   minSafeDistance = max(12.0, (speedKmh / 3.6) * 1.4) meters
         * Examples:
         *   0..30 km/h -> 12.0 m
         *   90 km/h    -> 35.0 m
         *   145 km/h   -> 56.4 m
         */
        fun computeMinSafeDistanceMeters(speedKmh: Int): Float {
            val speedMps = speedKmh.coerceAtLeast(0) / 3.6f
            return max(MIN_SAFE_FOLLOWING_METERS, speedMps * SAFE_HEADWAY_SECONDS)
        }

        fun classifyDynamicZone(distanceMeters: Float, speedKmh: Int): DistanceZone {
            val dangerThreshold = computeMinSafeDistanceMeters(speedKmh)
            val cautionThreshold = max(
                MIN_CAUTION_FOLLOWING_METERS,
                dangerThreshold * CAUTION_HEADWAY_MULTIPLIER
            )
            return when {
                distanceMeters < dangerThreshold -> DistanceZone.DANGER
                distanceMeters <= cautionThreshold -> DistanceZone.CAUTION
                else -> DistanceZone.SAFE
            }
        }
    }
}
