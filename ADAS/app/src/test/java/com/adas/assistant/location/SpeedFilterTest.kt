package com.adas.assistant.location

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedFilterTest {

    @Test
    fun `negative and non-finite speeds return zero`() {
        val filter = SpeedFilter()
        assertEquals(0, filter.update(-2.0f))
        assertEquals(0, filter.update(Float.NaN))
        assertEquals(0, filter.update(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `stationary GPS jitter below deadzone snaps to zero`() {
        val filter = SpeedFilter(stationaryDeadzoneKmh = 2.5f)
        // 0.5 m/s = 1.8 km/h < 2.5 km/h
        assertEquals(0, filter.update(0.5f))
    }

    @Test
    fun `first valid speed converts meters per second to kmh accurately`() {
        val filter = SpeedFilter()
        // 20 m/s = 72 km/h
        assertEquals(72, filter.update(20f))
    }

    @Test
    fun `subsequent updates apply exponential smoothing`() {
        val filter = SpeedFilter(smoothingAlpha = 0.5f)
        // 10 m/s -> 36 km/h
        assertEquals(36, filter.update(10f))
        // 20 m/s -> 72 km/h, smoothed: 0.5 * 72 + 0.5 * 36 = 54
        assertEquals(54, filter.update(20f))
    }
}
