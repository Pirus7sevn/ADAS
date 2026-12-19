package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DistanceZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DistanceEstimatorTest {

    @Test
    fun `triangle similarity computes expected distance for calibrated car height`() {
        val config = DistanceCalibrationConfig(
            focalLengthFactor = 1.0f,
            defaultVehicleHeightMeters = 1.50f,
            classHeightsMeters = mapOf("car" to 1.50f, "truck" to 3.00f)
        )
        val estimator = DistanceEstimator(config)

        // imageHeightPx = 1000, focalLengthPx = 1000, car height = 1.5m, boxHeight = 100px -> 15.0m
        val distance = estimator.estimateDistanceMeters(
            vehicleLabel = "car",
            boxHeightPx = 100f,
            imageHeightPx = 1000
        )
        assertEquals(15.0f, distance, 0.05f)
    }

    @Test
    fun `truck yields larger estimated distance than car for identical box height`() {
        val estimator = DistanceEstimator()
        val carDistance = estimator.estimateDistanceMeters("car", 120f, 720)
        val truckDistance = estimator.estimateDistanceMeters("truck", 120f, 720)
        assertTrue(truckDistance > carDistance)
    }

    @Test
    fun `distance zones classify under 15m danger, 15 to 30m caution, over 30m safe`() {
        val estimator = DistanceEstimator()
        assertEquals(DistanceZone.DANGER, estimator.classifyZone(14.9f))
        assertEquals(DistanceZone.CAUTION, estimator.classifyZone(15.0f))
        assertEquals(DistanceZone.CAUTION, estimator.classifyZone(30.0f))
        assertEquals(DistanceZone.SAFE, estimator.classifyZone(30.1f))
    }

    @Test
    fun `tiny or invalid box heights clamp safely without infinity`() {
        val estimator = DistanceEstimator()
        val max = DistanceCalibrationConfig.MAX_DISTANCE_METERS
        assertEquals(max, estimator.estimateDistanceMeters("car", 0f, 720), 0.1f)
        assertEquals(max, estimator.estimateDistanceMeters("car", Float.NaN, 720), 0.1f)
    }

    @Test
    fun `dynamic safe following distance scales with speed for highway FCW`() {
        assertEquals(12.0f, DistanceEstimator.computeMinSafeDistanceMeters(0), 0.05f)
        assertEquals(12.0f, DistanceEstimator.computeMinSafeDistanceMeters(30), 0.05f)
        assertEquals(35.0f, DistanceEstimator.computeMinSafeDistanceMeters(90), 0.1f)
        assertEquals(56.39f, DistanceEstimator.computeMinSafeDistanceMeters(145), 0.15f)

        // At 50 km/h (safe threshold ~19.4m), a vehicle at 40m is SAFE
        assertEquals(DistanceZone.SAFE, DistanceEstimator.classifyDynamicZone(40.0f, speedKmh = 50))
        // At 145 km/h (safe threshold ~56.4m), a vehicle at 40m triggers DANGER early
        assertEquals(DistanceZone.DANGER, DistanceEstimator.classifyDynamicZone(40.0f, speedKmh = 145))
    }
}
