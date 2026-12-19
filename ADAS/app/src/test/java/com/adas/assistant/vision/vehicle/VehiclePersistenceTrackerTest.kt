package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VehiclePersistenceTrackerTest {

    @Test
    fun `ego vehicle persists for 850ms even at 50 FPS and expires afterwards`() {
        val tracker = VehiclePersistenceTracker(egoHoldDurationMs = 850L, sideHoldDurationMs = 450L)
        val egoCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.40f,
            normalizedBox = NormalizedRect(0.42f, 0.56f, 0.58f, 0.78f),
            distanceMeters = 12.0f,
            zone = DistanceZone.DANGER
        )

        var nowMs = 1_000L
        assertEquals(1, tracker.onDetectionsUpdated(listOf(egoCar), nowMs).size)

        repeat(40) {
            nowMs += 20L
            val held = tracker.onHudFrameTick(nowMs)
            assertEquals(1, held.size)
            assertEquals(0.78f, held[0].normalizedBox.bottom, 0.001f)
        }

        nowMs += 60L
        assertTrue(tracker.onHudFrameTick(nowMs).isEmpty())
    }

    @Test
    fun `matched vehicle coordinates smooth via EMA`() {
        val tracker = VehiclePersistenceTracker(smoothingAlpha = 0.5f)
        val first = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.9f,
            normalizedBox = NormalizedRect(0.40f, 0.50f, 0.60f, 0.70f),
            distanceMeters = 20.0f,
            zone = DistanceZone.CAUTION
        )
        val second = first.copy(
            normalizedBox = NormalizedRect(0.40f, 0.50f, 0.60f, 0.80f),
            distanceMeters = 16.0f
        )

        tracker.onDetectionsUpdated(listOf(first), 1_000L)
        val updated = tracker.onDetectionsUpdated(listOf(second), 1_066L)
        assertEquals(1, updated.size)
        assertEquals(0.75f, updated[0].normalizedBox.bottom, 0.005f)
    }

    @Test
    fun `class-agnostic NMS collapses stacked car truck bus boxes on same sedan to single box`() {
        val carBox = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.72f,
            normalizedBox = NormalizedRect(0.20f, 0.52f, 0.38f, 0.68f),
            distanceMeters = 16.0f,
            zone = DistanceZone.CAUTION
        )
        val truckBox = DetectedVehicle(
            label = "truck",
            displayLabel = "KAMYON",
            confidence = 0.54f,
            normalizedBox = NormalizedRect(0.19f, 0.50f, 0.39f, 0.69f),
            distanceMeters = 30.0f,
            zone = DistanceZone.CAUTION
        )
        val busBox = DetectedVehicle(
            label = "bus",
            displayLabel = "OTOBÜS",
            confidence = 0.46f,
            normalizedBox = NormalizedRect(0.20f, 0.51f, 0.39f, 0.68f),
            distanceMeters = 32.0f,
            zone = DistanceZone.SAFE
        )

        val nmsResult = VehicleDetector.applyClassAgnosticNms(listOf(truckBox, busBox, carBox))
        assertEquals(1, nmsResult.size)
        assertEquals("car", nmsResult[0].label)
        assertEquals("ARABA", nmsResult[0].displayLabel)
    }

    @Test
    fun `majority vote prevents side-lane sedan from flickering into KAMYON or spawning ghost duplicates`() {
        val tracker = VehiclePersistenceTracker()
        val box = NormalizedRect(0.18f, 0.54f, 0.36f, 0.68f) // side lane car proportions

        val carFrame = DetectedVehicle("car", "ARABA", 0.68f, box, 15.0f, DistanceZone.CAUTION)
        val truckGlitch = DetectedVehicle("truck", "KAMYON", 0.52f, box, 30.0f, DistanceZone.CAUTION)

        tracker.onDetectionsUpdated(listOf(carFrame), 1_000L)
        tracker.onDetectionsUpdated(listOf(carFrame), 1_066L)
        val afterGlitch = tracker.onDetectionsUpdated(listOf(truckGlitch), 1_132L)

        // Must remain a single tracked vehicle (no stacked ghost box) with stable ARABA label
        assertEquals(1, afterGlitch.size)
        assertEquals("car", afterGlitch[0].label)
        assertEquals("ARABA", afterGlitch[0].displayLabel)
        assertEquals(15.0f, afterGlitch[0].distanceMeters, 1.0f)
    }

    @Test
    fun `giant full-windshield fake KAMYON boxes are rejected and nested 55 percent boxes collapse`() {
        val tracker = VehiclePersistenceTracker()
        val giantWindshieldTruck = DetectedVehicle(
            label = "truck",
            displayLabel = "KAMYON",
            confidence = 0.89f,
            normalizedBox = NormalizedRect(0.03f, 0.16f, 0.96f, 0.89f),
            distanceMeters = 2.4f,
            zone = DistanceZone.DANGER
        )
        val realAheadCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.76f,
            normalizedBox = NormalizedRect(0.41f, 0.54f, 0.59f, 0.74f),
            distanceMeters = 14.5f,
            zone = DistanceZone.CAUTION
        )
        // Outer truck box has IoU ~0.27 (< 0.30) with realAheadCar, but contains >65% of realAheadCar
        val nestedOuterTruck = DetectedVehicle(
            label = "truck",
            displayLabel = "KAMYON",
            confidence = 0.51f,
            normalizedBox = NormalizedRect(0.34f, 0.42f, 0.66f, 0.81f),
            distanceMeters = 9.0f,
            zone = DistanceZone.DANGER
        )

        val tracked = tracker.onDetectionsUpdated(
            freshDetections = listOf(giantWindshieldTruck, nestedOuterTruck, realAheadCar),
            timestampMs = 1_000L
        )
        assertEquals(1, tracked.size)
        assertEquals("car", tracked[0].label)
        assertEquals("ARABA", tracked[0].displayLabel)

        // Large real semi-truck / TIR entering from right side (left = 0.22 >= 0.08, width = 0.76) MUST be kept
        val rightEdgeSemiTruck = DetectedVehicle(
            label = "truck",
            displayLabel = "KAMYON",
            confidence = 0.84f,
            normalizedBox = NormalizedRect(0.22f, 0.14f, 0.98f, 0.88f),
            distanceMeters = 6.8f,
            zone = DistanceZone.DANGER
        )
        assertTrue(VehicleDetector.isPlausibleVehicleBox(rightEdgeSemiTruck.normalizedBox))
        assertTrue(!VehicleDetector.isPlausibleVehicleBox(giantWindshieldTruck.normalizedBox))
    }

    @Test
    fun `floating roadside sign and bridge pier boxes without road contact are rejected`() {
        val tracker = VehiclePersistenceTracker()
        val floatingSignAsTruck = DetectedVehicle(
            label = "truck",
            displayLabel = "KAMYON",
            confidence = 0.58f,
            normalizedBox = NormalizedRect(0.76f, 0.20f, 0.90f, 0.44f), // bottom = 0.44 < 0.48
            distanceMeters = 18.0f,
            zone = DistanceZone.CAUTION
        )
        val groundedCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.74f,
            normalizedBox = NormalizedRect(0.43f, 0.56f, 0.57f, 0.72f),
            distanceMeters = 17.5f,
            zone = DistanceZone.CAUTION
        )

        val result = tracker.onDetectionsUpdated(
            freshDetections = listOf(floatingSignAsTruck, groundedCar),
            timestampMs = 1_000L
        )
        assertEquals(1, result.size)
        assertEquals("car", result[0].label)
    }

    @Test
    fun `tunnel low-light adaptation lowers car threshold and restores when ambient light recovers`() {
        // Enters low-light below 72 luma, holds in hysteresis band (72..84), exits above 84 luma
        val enteredTunnel = VehicleDetector.evaluateLowLightState(currentlyLowLight = false, smoothedLuma = 58f)
        assertTrue(enteredTunnel)
        val steadyInHysteresis = VehicleDetector.evaluateLowLightState(currentlyLowLight = true, smoothedLuma = 78f)
        assertTrue(steadyInHysteresis)
        val exitedTunnel = VehicleDetector.evaluateLowLightState(currentlyLowLight = true, smoothedLuma = 96f)
        assertTrue(!exitedTunnel)

        val normalEgoThreshold = VehicleDetector.resolveClassScoreThreshold(
            rawLabel = "car",
            isEgoCorridor = true,
            isLowLight = false
        )
        val tunnelEgoThreshold = VehicleDetector.resolveClassScoreThreshold(
            rawLabel = "car",
            isEgoCorridor = true,
            isLowLight = true
        )
        assertEquals(0.40f, normalEgoThreshold, 0.001f)
        assertEquals(0.33f, tunnelEgoThreshold, 0.001f)
        assertTrue(tunnelEgoThreshold < normalEgoThreshold)
    }
}
