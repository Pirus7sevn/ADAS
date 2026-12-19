package com.adas.assistant.vision.lane

import com.adas.assistant.core.model.NormalizedRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaneGeometryAnalyzerTest {

    private fun linePoints(
        bottomX: Float,
        topX: Float,
        dashed: Boolean = false,
        startY: Int = 112,
        endY: Int = 158
    ): List<RidgePoint> {
        val result = ArrayList<RidgePoint>()
        for (y in startY..endY) {
            if (dashed && ((y - 112) / 6) % 2 != 0) continue
            val t = (158.4f - y) / 46.8f
            val x = (bottomX + (topX - bottomX) * t) * FRAME_WIDTH
            result.add(RidgePoint(x = x, y = y.toFloat(), weight = 1.5f))
        }
        return result
    }

    @Test
    fun `solid left and dashed right lane draw cleanly across 0_62 to 0_88 without departure`() {
        val analyzer = LaneGeometryAnalyzer()
        val points = linePoints(0.30f, 0.46f) + linePoints(0.74f, 0.56f, dashed = true)

        val state = analyzer.update(
            points = points,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )

        assertNotNull(state.leftLine)
        assertNotNull(state.rightLine)
        assertEquals(0.62f, state.leftLine!!.top.y, 0.005f)
        assertEquals(0.88f, state.leftLine!!.bottom.y, 0.005f)
        assertEquals(0.62f, state.rightLine!!.top.y, 0.005f)
        assertEquals(0.88f, state.rightLine!!.bottom.y, 0.005f)
        assertFalse(state.isLeftDeparting)
        assertFalse(state.isRightDeparting)
    }

    @Test
    fun `inner ego left lane is preferred over outer left lane`() {
        val analyzer = LaneGeometryAnalyzer()
        val points = linePoints(0.10f, 0.40f) +
            linePoints(0.30f, 0.46f) +
            linePoints(0.74f, 0.56f)

        val state = analyzer.update(
            points = points,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )

        assertNotNull(state.leftLine)
        assertEquals(0.30f, state.leftLine!!.bottom.x, 0.03f)
    }

    @Test
    fun `time-based persistence holds faded lines up to 500ms and clears past 600ms`() {
        val analyzer = LaneGeometryAnalyzer()
        val initialPoints = linePoints(0.30f, 0.46f) + linePoints(0.74f, 0.56f)

        var t = 1_000L
        val initial = analyzer.update(
            points = initialPoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = t
        )
        assertNotNull(initial.leftLine)
        assertNotNull(initial.rightLine)
        assertEquals(1.0f, initial.rightLine!!.confidenceAlpha, 0.01f)

        repeat(25) {
            t += 20L
            val held = analyzer.update(
                points = emptyList(),
                vehicleBoxes = emptyList(),
                frameWidth = FRAME_WIDTH,
                frameHeight = FRAME_HEIGHT,
                timestampMs = t
            )
            assertNotNull(held.leftLine)
            assertNotNull(held.rightLine)
            assertTrue(held.leftLine!!.confidenceAlpha < 1.0f)
            assertTrue(held.rightLine!!.confidenceAlpha < 1.0f)
        }

        val cleared = analyzer.update(
            points = emptyList(),
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_700L
        )
        assertNull(cleared.leftLine)
        assertNull(cleared.rightLine)
    }

    @Test
    fun `lane departure requires 400ms continuous intrusion into calibrated center band`() {
        val analyzer = LaneGeometryAnalyzer()
        val departingRightPoints = linePoints(0.535f, 0.480f)

        var t = 1_000L
        // t = 1000..1380 (elapsed < 400 ms) must stay pending / false
        while (t <= 1_380L) {
            val state = analyzer.update(
                points = departingRightPoints,
                vehicleBoxes = emptyList(),
                frameWidth = FRAME_WIDTH,
                frameHeight = FRAME_HEIGHT,
                timestampMs = t
            )
            assertFalse("Should not depart at t=$t", state.isRightDeparting)
            t += 20L
        }

        // t = 1400 (elapsed >= 400 ms) confirms departure
        val confirmed = analyzer.update(
            points = departingRightPoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_400L
        )
        assertTrue(confirmed.isRightDeparting)
        assertTrue(confirmed.rightLine?.isDeparting == true)
    }

    @Test
    fun `off-center windshield camera mount auto-calibrates midpoint and prevents false right departure`() {
        val analyzer = LaneGeometryAnalyzer()
        // Phone mounted right-of-center: right lane sits at 0.54 (which previously triggered <= 0.56)
        // while left lane sits at 0.22 -> true lane center is ~0.38.
        val offCenterSteadyLane = linePoints(0.22f, 0.41f) + linePoints(0.54f, 0.485f)

        var t = 1_000L
        repeat(40) {
            val state = analyzer.update(
                points = offCenterSteadyLane,
                vehicleBoxes = emptyList(),
                frameWidth = FRAME_WIDTH,
                frameHeight = FRAME_HEIGHT,
                timestampMs = t
            )
            assertFalse("False right departure at t=$t", state.isRightDeparting)
            assertFalse("False left departure at t=$t", state.isLeftDeparting)
            assertTrue(state.calibratedCenterX < 0.44f)
            t += 25L
        }
    }

    @Test
    fun `insufficient scattered evidence yields no lanes`() {
        val analyzer = LaneGeometryAnalyzer()
        val scattered = listOf(
            RidgePoint(80f, 120f, 1.5f),
            RidgePoint(210f, 136f, 1.5f),
            RidgePoint(250f, 152f, 1.5f)
        )

        val state = analyzer.update(
            points = scattered,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )

        assertNull(state.leftLine)
        assertNull(state.rightLine)
    }

    @Test
    fun `horizontal single-row artifacts are rejected`() {
        val analyzer = LaneGeometryAnalyzer()
        val horizontalPoints = (60..140 step 2).map { x ->
            RidgePoint(x = x.toFloat(), y = 140f, weight = 1.5f)
        }

        val state = analyzer.update(
            points = horizontalPoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )

        assertNull(state.leftLine)
    }

    @Test
    fun `vertical sign poles and reverse-sloped single lines are strictly rejected`() {
        val analyzer = LaneGeometryAnalyzer()
        // Nearly vertical pole (~87 deg) on left half and reverse-sloped artifact
        val verticalLeftPole = linePoints(0.38f, 0.388f)
        val reverseLeftEdge = linePoints(0.38f, 0.31f)
        val verticalRightPole = linePoints(0.64f, 0.632f)

        val poleState = analyzer.update(
            points = verticalLeftPole + verticalRightPole,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertNull(poleState.leftLine)
        assertNull(poleState.rightLine)

        val reverseState = analyzer.update(
            points = reverseLeftEdge,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_100L
        )
        assertNull(reverseState.leftLine)
    }

    @Test
    fun `ego vehicle cutoff holds 800ms after box disappears and releases cleanly`() {
        val analyzer = LaneGeometryAnalyzer()
        val lanePoints = linePoints(0.30f, 0.46f) + linePoints(0.74f, 0.56f)
        val egoBox = listOf(NormalizedRect(0.42f, 0.55f, 0.58f, 0.78f))

        val initial = analyzer.update(
            points = lanePoints,
            vehicleBoxes = egoBox,
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertEquals(0.786f, initial.drawTopLimitY, 0.01f)

        val held = analyzer.update(
            points = lanePoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_500L
        )
        assertEquals(0.786f, held.drawTopLimitY, 0.01f)

        val released = analyzer.update(
            points = lanePoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 2_300L
        )
        assertEquals(0.62f, released.drawTopLimitY, 0.005f)
    }

    @Test
    fun `dynamic sky horizon clamps lane top below sky and prevents two lanes on left barrier`() {
        val analyzer = LaneGeometryAnalyzer()
        val highwayPoints = linePoints(0.28f, 0.45f) + linePoints(0.74f, 0.56f)

        val skyClamped = analyzer.update(
            points = highwayPoints,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L,
            dynamicHorizonRatio = 0.72f
        )
        assertNotNull(skyClamped.leftLine)
        assertNotNull(skyClamped.rightLine)
        assertTrue(skyClamped.leftLine!!.top.y >= 0.719f)
        assertTrue(skyClamped.rightLine!!.top.y >= 0.719f)

        // Two lines both sitting in the left half (e.g. left barrier edges at 0.14 and 0.45)
        // must never form a dual lane corridor (right lane strictly requires bottomX >= 0.52)
        val barrierAnalyzer = LaneGeometryAnalyzer()
        val leftHalfBarrierLines = linePoints(0.14f, 0.36f) + linePoints(0.45f, 0.49f)
        val barrierState = barrierAnalyzer.update(
            points = leftHalfBarrierLines,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertNull(barrierState.rightLine)
    }

    @Test
    fun `single lane stops just above highest detected ridge point and rejects shallow barrier slope`() {
        val analyzer = LaneGeometryAnalyzer()
        // Short lower-half left lane detected only between y = 136..158 (yNorm ~0.755..0.88)
        val partialSingleLeft = linePoints(0.30f, 0.45f, startY = 136, endY = 158)
        val partialState = analyzer.update(
            points = partialSingleLeft,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertNotNull(partialState.leftLine)
        assertNull(partialState.rightLine)
        // Must NOT extrapolate all the way up to 0.62; top.y stays near 136/180 - 0.015 = ~0.74
        assertTrue(partialState.leftLine!!.top.y >= 0.73f)

        // Overly shallow single-lane barrier line (delta = 0.35 > 0.28) is rejected
        val shallowAnalyzer = LaneGeometryAnalyzer()
        val shallowBarrier = linePoints(0.09f, 0.44f)
        val shallowState = shallowAnalyzer.update(
            points = shallowBarrier,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertNull(shallowState.leftLine)

        // Short shaky single-lane stub (< 25% of ROI height: y = 150..158 is only ~17% of ROI) is rejected
        val stubAnalyzer = LaneGeometryAnalyzer()
        val shortSingleStub = linePoints(0.30f, 0.45f, startY = 150, endY = 158)
        val stubState = stubAnalyzer.update(
            points = shortSingleStub,
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_000L
        )
        assertNull(stubState.leftLine)
    }

    @Test
    fun `restored persisted lane center calibration survives temporary reset and clears on explicit recalibrate`() {
        val analyzer = LaneGeometryAnalyzer()
        analyzer.restoreCalibratedCenter(centerX = 0.43f, hasSavedCalibration = true)

        val stateAfterCacheReset = run {
            analyzer.reset()
            analyzer.update(
                points = emptyList(),
                vehicleBoxes = emptyList(),
                frameWidth = FRAME_WIDTH,
                frameHeight = FRAME_HEIGHT,
                timestampMs = 1_000L
            )
        }
        assertEquals(0.43f, stateAfterCacheReset.calibratedCenterX, 0.001f)

        analyzer.recalibrateCenter()
        val stateAfterExplicitReset = analyzer.update(
            points = emptyList(),
            vehicleBoxes = emptyList(),
            frameWidth = FRAME_WIDTH,
            frameHeight = FRAME_HEIGHT,
            timestampMs = 1_100L
        )
        assertEquals(0.50f, stateAfterExplicitReset.calibratedCenterX, 0.001f)
    }

    private companion object {
        const val FRAME_WIDTH = 320f
        const val FRAME_HEIGHT = 180f
    }
}
