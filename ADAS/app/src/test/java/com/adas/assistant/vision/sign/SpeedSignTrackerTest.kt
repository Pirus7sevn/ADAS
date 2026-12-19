package com.adas.assistant.vision.sign

import com.adas.assistant.core.model.DetectedSignCandidate
import com.adas.assistant.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedSignTrackerTest {

    @Test
    fun `parses standard speed limit signs 20 to 130 including LED zero glyph recovery`() {
        assertEquals(20, SpeedSignTracker.parseSpeedLimitText("20"))
        assertEquals(50, SpeedSignTracker.parseSpeedLimitText("50"))
        assertEquals(60, SpeedSignTracker.parseSpeedLimitText("60"))
        assertEquals(60, SpeedSignTracker.parseSpeedLimitText("6O"))
        assertEquals(100, SpeedSignTracker.parseSpeedLimitText("100"))
        assertEquals(100, SpeedSignTracker.parseSpeedLimitText("10O"))
        assertEquals(120, SpeedSignTracker.parseSpeedLimitText("120\nkm/s"))
        assertEquals(130, SpeedSignTracker.parseSpeedLimitText("130"))
    }

    @Test
    fun `rejects non-standard numbers plates distances FPS version strings and highway codes`() {
        assertNull(SpeedSignTracker.parseSpeedLimitText("15"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("47"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("140"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("34 ABC 60"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("06 TR 100"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("18.6 m"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("60 m"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("48 FPS"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("V1.6"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("D-100"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("E80"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("O-4"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("O20"))
        assertNull(SpeedSignTracker.parseSpeedLimitText("2026"))
    }

    @Test
    fun `high-confidence verified ring match activates immediately on first reading`() {
        val tracker = SpeedSignTracker()

        val immediate100 = tracker.onFrameEvaluated(
            detectedSpeedKmh = 100,
            timestampMs = 1_000L,
            isHighConfidence = true
        )
        assertEquals(100, immediate100.activeLimitKmh)

        val immediate60 = tracker.onFrameEvaluated(
            detectedSpeedKmh = 60,
            timestampMs = 2_500L,
            isHighConfidence = true
        )
        assertEquals(60, immediate60.activeLimitKmh)
    }

    @Test
    fun `distant standard candidate confirms in 2 hits and ignores single-frame glitch`() {
        val tracker = SpeedSignTracker(
            SpeedSignConfig(
                minConfirmations = 2,
                confirmWindowMs = 2_000L,
                holdDurationMs = 14_000L
            )
        )

        val first = tracker.onFrameEvaluated(detectedSpeedKmh = 60, timestampMs = 1_000L, isHighConfidence = false)
        assertNull(first.activeLimitKmh)

        val glitch = tracker.onFrameEvaluated(detectedSpeedKmh = 90, timestampMs = 1_090L, isHighConfidence = false)
        assertNull(glitch.activeLimitKmh)

        assertNull(tracker.onFrameEvaluated(detectedSpeedKmh = 60, timestampMs = 1_180L, isHighConfidence = false).activeLimitKmh)
        val confirmed = tracker.onFrameEvaluated(detectedSpeedKmh = 60, timestampMs = 1_270L, isHighConfidence = false)
        assertEquals(60, confirmed.activeLimitKmh)
    }

    @Test
    fun `debug candidate boxes persist across intermediate HUD frames and clear promptly`() {
        val tracker = SpeedSignTracker(
            SpeedSignConfig(
                debugCandidateHoldMs = 340L,
                emptyScanClearDebugMs = 210L
            )
        )
        val cand = DetectedSignCandidate(
            normalizedBox = NormalizedRect(0.78f, 0.22f, 0.86f, 0.34f),
            recognizedSpeedKmh = 60,
            timestampMs = 1_000L
        )

        val scan1 = tracker.onFrameEvaluated(
            detectedSpeedKmh = 60,
            timestampMs = 1_000L,
            isHighConfidence = true,
            debugCandidates = listOf(cand)
        )
        assertEquals(1, scan1.debugCandidates.size)

        // Intermediate 50 FPS lane tick 40 ms later keeps the debug overlay steady
        val hudTick = tracker.currentState(1_040L)
        assertEquals(1, hudTick.debugCandidates.size)
        assertEquals(60, hudTick.debugCandidates.first().recognizedSpeedKmh)

        // Empty TSR scan past emptyScanClearDebugMs clears the debug overlay while keeping active speed limit
        val afterPass = tracker.onFrameEvaluated(
            detectedSpeedKmh = null,
            timestampMs = 1_260L,
            isHighConfidence = false,
            debugCandidates = emptyList()
        )
        assertTrue(afterPass.debugCandidates.isEmpty())
        assertEquals(60, afterPass.activeLimitKmh)
    }

    @Test
    fun `fast pre-OCR candidate updates box position immediately while carrying recent recognized speed`() {
        val tracker = SpeedSignTracker()
        val initialRecognized = DetectedSignCandidate(
            normalizedBox = NormalizedRect(0.74f, 0.24f, 0.82f, 0.35f),
            recognizedSpeedKmh = 60,
            timestampMs = 1_000L
        )
        tracker.onFrameEvaluated(
            detectedSpeedKmh = 60,
            timestampMs = 1_000L,
            isHighConfidence = true,
            debugCandidates = listOf(initialRecognized)
        )

        // Next frame 45 ms later: sign moved slightly right, pre-OCR fast callback fires immediately
        val movedPreOcr = DetectedSignCandidate(
            normalizedBox = NormalizedRect(0.77f, 0.23f, 0.86f, 0.35f),
            recognizedSpeedKmh = null,
            timestampMs = 1_045L
        )
        val fastState = tracker.onFastCandidatesLocated(
            freshCandidates = listOf(movedPreOcr),
            timestampMs = 1_045L
        )
        assertEquals(1, fastState.debugCandidates.size)
        assertEquals(0.77f, fastState.debugCandidates.first().normalizedBox.left, 0.001f)
        assertEquals(60, fastState.debugCandidates.first().recognizedSpeedKmh)
    }
}
