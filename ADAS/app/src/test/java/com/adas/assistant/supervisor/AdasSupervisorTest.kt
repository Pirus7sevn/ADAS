package com.adas.assistant.supervisor

import com.adas.assistant.core.model.DetectedVehicle
import com.adas.assistant.core.model.DistanceZone
import com.adas.assistant.core.model.LaneLine
import com.adas.assistant.core.model.LaneState
import com.adas.assistant.core.model.LaneThresholdProfile
import com.adas.assistant.core.model.NormalizedPoint
import com.adas.assistant.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdasSupervisorTest {

    private fun makeDualLaneState(
        leftBottomX: Float = 0.25f,
        leftTopX: Float = 0.42f,
        rightBottomX: Float = 0.75f,
        rightTopX: Float = 0.58f
    ): LaneState {
        return LaneState(
            leftLine = LaneLine(
                bottom = NormalizedPoint(leftBottomX, 0.88f),
                top = NormalizedPoint(leftTopX, 0.64f)
            ),
            rightLine = LaneLine(
                bottom = NormalizedPoint(rightBottomX, 0.88f),
                top = NormalizedPoint(rightTopX, 0.64f)
            )
        )
    }

    private fun makeEgoVehicle(distanceMeters: Float, zone: DistanceZone): DetectedVehicle {
        return DetectedVehicle(
            label = "car",
            displayLabel = "ARABA",
            confidence = 0.78f,
            normalizedBox = NormalizedRect(0.42f, 0.52f, 0.58f, 0.78f),
            distanceMeters = distanceMeters,
            zone = zone,
            isInEgoCorridor = true
        )
    }

    @Test
    fun laneWatchdog_resetsSuppressesAndRelocksAfterSuddenWidthDistortion() {
        val watchdog = LaneWatchdog()
        var resetCalls = 0
        var appliedProfile = LaneThresholdProfile.STANDART

        // Baseline valid frame
        val baseline = watchdog.inspectAndHeal(
            rawLaneState = makeDualLaneState(leftBottomX = 0.25f, rightBottomX = 0.75f),
            avgLuma = 182,
            roiMeanLuma = 170,
            sourceAspectRatio = 16f / 9f,
            timestampMs = 1_000L,
            onResetLaneTracker = { resetCalls++ },
            onApplyProfile = { appliedProfile = it }
        )
        assertTrue(baseline.effectiveLaneState.hasDetectedLines)

        // Sudden > 35% width expansion (0.50 -> 0.82 = +64%) under high brightness
        val glitch = watchdog.inspectAndHeal(
            rawLaneState = makeDualLaneState(leftBottomX = 0.08f, rightBottomX = 0.90f),
            avgLuma = 185,
            roiMeanLuma = 172,
            sourceAspectRatio = 16f / 9f,
            timestampMs = 1_033L,
            onResetLaneTracker = { resetCalls++ },
            onApplyProfile = { appliedProfile = it }
        )
        assertTrue(glitch.triggeredAutoReset)
        assertEquals(1, resetCalls)
        assertEquals(1, glitch.totalAutoResetCount)
        assertEquals(LaneWatchdog.DEBUG_TOAST_LANE_RECALIBRATED, glitch.debugToastMessage)
        assertEquals(LaneThresholdProfile.PARLAMA_ISLAK, appliedProfile)
        assertFalse(glitch.effectiveLaneState.hasDetectedLines)

        // Inside ~230ms suppression window -> still suppressed even on clean input
        val duringSuppress = watchdog.inspectAndHeal(
            rawLaneState = makeDualLaneState(),
            avgLuma = 130,
            roiMeanLuma = 110,
            sourceAspectRatio = 16f / 9f,
            timestampMs = 1_150L,
            onResetLaneTracker = { resetCalls++ },
            onApplyProfile = { appliedProfile = it }
        )
        assertFalse(duringSuppress.effectiveLaneState.hasDetectedLines)

        // After 230ms + 3 consecutive consistent frames -> resumes cleanly
        watchdog.inspectAndHeal(
            rawLaneState = makeDualLaneState(),
            avgLuma = 128,
            roiMeanLuma = 108,
            sourceAspectRatio = 16f / 9f,
            timestampMs = 1_270L,
            onResetLaneTracker = { resetCalls++ },
            onApplyProfile = { appliedProfile = it }
        )
        val resumed = watchdog.inspectAndHeal(
            rawLaneState = makeDualLaneState(),
            avgLuma = 128,
            roiMeanLuma = 108,
            sourceAspectRatio = 16f / 9f,
            timestampMs = 1_303L,
            onResetLaneTracker = { resetCalls++ },
            onApplyProfile = { appliedProfile = it }
        )
        assertTrue(resumed.effectiveLaneState.hasDetectedLines)
    }

    @Test
    fun distanceSanityFilter_suppressesSingleFrameImpossibleSpikeAndConfirmsTwoFrameBraking() {
        val filter = DistanceSanityFilter()

        // Stable 18.0 m lead vehicle at 30 km/h (dynamic danger threshold = 12.0 m)
        val f1 = filter.evaluate(
            classifiedVehicles = listOf(makeEgoVehicle(18.0f, DistanceZone.CAUTION)),
            speedKmh = 30,
            vehicleInferenceSeq = 1L,
            timestampMs = 1_000L
        )
        assertFalse(f1.isFcwDangerConfirmed)
        assertEquals(18.0f, f1.nearestEgoVehicle?.distanceMeters)

        // Transient single-frame impossible spike: 18.0 m -> 5.5 m in 33 ms
        val f2Spike = filter.evaluate(
            classifiedVehicles = listOf(makeEgoVehicle(5.5f, DistanceZone.DANGER)),
            speedKmh = 30,
            vehicleInferenceSeq = 2L,
            timestampMs = 1_033L
        )
        assertFalse(f2Spike.isFcwDangerConfirmed)
        assertEquals(18.0f, f2Spike.nearestEgoVehicle?.distanceMeters)

        // Reverts to 17.5 m on next frame -> counted as suppressed false alarm!
        val f3Revert = filter.evaluate(
            classifiedVehicles = listOf(makeEgoVehicle(17.5f, DistanceZone.CAUTION)),
            speedKmh = 30,
            vehicleInferenceSeq = 3L,
            timestampMs = 1_066L
        )
        assertFalse(f3Revert.isFcwDangerConfirmed)
        assertEquals(1, f3Revert.totalSuppressedFalseAlarms)

        // Genuine 2-frame hard braking / sudden cut-in inside danger threshold (9.8 m -> 9.4 m)
        val cutIn1 = filter.evaluate(
            classifiedVehicles = listOf(makeEgoVehicle(9.8f, DistanceZone.DANGER)),
            speedKmh = 30,
            vehicleInferenceSeq = 4L,
            timestampMs = 1_132L
        )
        assertFalse(cutIn1.isFcwDangerConfirmed)

        val cutIn2 = filter.evaluate(
            classifiedVehicles = listOf(makeEgoVehicle(9.4f, DistanceZone.DANGER)),
            speedKmh = 30,
            vehicleInferenceSeq = 5L,
            timestampMs = 1_198L
        )
        assertTrue(cutIn2.isFcwDangerConfirmed)
        assertNotNull(cutIn2.nearestEgoVehicle)
        assertEquals(DistanceZone.DANGER, cutIn2.nearestEgoVehicle?.zone)
    }

    @Test
    fun tsrRecoveryAgent_gatesLowSpeedTruckStickerAtHighwaySpeed() {
        val agent = TsrRecoveryAgent()
        try {
            // At 115 km/h (>= 95 km/h), reading "20" with moderate circularity (0.68) rejects single-frame confirm
            val blocked = agent.evaluateSpeedContextSanity(
                detectedSpeedKmh = 20,
                currentSpeedKmh = 115,
                ringCircularityScore = 0.68f,
                rawHighConfidence = true
            )
            assertFalse(blocked.allowSingleFrameConfirm)
            assertTrue(blocked.gatedHighwayLowSpeedAnomaly)

            // Exceptionally high circularity (>= 0.87) or normal highway limit ("90") is allowed
            val highRing = agent.evaluateSpeedContextSanity(
                detectedSpeedKmh = 30,
                currentSpeedKmh = 105,
                ringCircularityScore = 0.91f,
                rawHighConfidence = true
            )
            assertTrue(highRing.allowSingleFrameConfirm)

            val normalHighway = agent.evaluateSpeedContextSanity(
                detectedSpeedKmh = 90,
                currentSpeedKmh = 115,
                ringCircularityScore = 0.68f,
                rawHighConfidence = true
            )
            assertTrue(normalHighway.allowSingleFrameConfirm)
            assertNull(null)
        } finally {
            agent.close()
        }
    }
}
