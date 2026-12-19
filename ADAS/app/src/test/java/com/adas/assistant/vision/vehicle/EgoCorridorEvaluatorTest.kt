package com.adas.assistant.vision.vehicle

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EgoCorridorEvaluatorTest {

    @Test
    fun `center 38pct to 62pct car triggers danger while side lane car at 32pct is never red`() {
        val egoCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.9f,
            normalizedBox = NormalizedRect(0.42f, 0.58f, 0.58f, 0.76f), // centerX = 0.50
            distanceMeters = 11.0f,
            zone = DistanceZone.DANGER
        )
        val leftWhiteCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.88f,
            normalizedBox = NormalizedRect(0.22f, 0.55f, 0.42f, 0.78f), // centerX = 0.32 (< 0.38)
            distanceMeters = 10.5f,
            zone = DistanceZone.DANGER
        )
        val wideLanes = LaneState(
            leftLine = LaneLine(NormalizedPoint(0.20f, 0.88f), NormalizedPoint(0.36f, 0.62f)),
            rightLine = LaneLine(NormalizedPoint(0.80f, 0.88f), NormalizedPoint(0.64f, 0.62f))
        )

        val classified = EgoCorridorEvaluator.applyCorridorClassification(
            vehicles = listOf(egoCar, leftWhiteCar),
            laneState = wideLanes
        )

        assertTrue(classified[0].isInEgoCorridor)
        assertEquals(DistanceZone.DANGER, classified[0].zone)

        assertFalse(classified[1].isInEgoCorridor)
        assertEquals(DistanceZone.CAUTION, classified[1].zone)
    }

    @Test
    fun `active dual lane lines constrain ego corridor inside 38pct to 62pct`() {
        val lanes = LaneState(
            leftLine = LaneLine(
                bottom = NormalizedPoint(0.24f, 0.88f),
                top = NormalizedPoint(0.42f, 0.62f)
            ),
            rightLine = LaneLine(
                bottom = NormalizedPoint(0.76f, 0.88f),
                top = NormalizedPoint(0.58f, 0.62f)
            )
        )
        val adjacentLeftCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.85f,
            normalizedBox = NormalizedRect(0.10f, 0.62f, 0.28f, 0.78f),
            distanceMeters = 13.0f,
            zone = DistanceZone.DANGER
        )
        val aheadEgoCar = DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.91f,
            normalizedBox = NormalizedRect(0.43f, 0.62f, 0.56f, 0.76f),
            distanceMeters = 14.0f,
            zone = DistanceZone.DANGER
        )

        val classified = EgoCorridorEvaluator.applyCorridorClassification(
            vehicles = listOf(adjacentLeftCar, aheadEgoCar),
            laneState = lanes
        )

        assertFalse(classified[0].isInEgoCorridor)
        assertTrue(classified[1].isInEgoCorridor)
    }
}
