package com.adas.assistant.location

import kotlin.math.roundToInt

/**
 * Converts raw GPS speed (m/s) to smoothed km/h while suppressing stationary GPS drift.
 */
class SpeedFilter(
    private val smoothingAlpha: Float = 0.35f,
    private val stationaryDeadzoneKmh: Float = 2.5f
) {
    private var emaKmh: Float? = null

    fun update(speedMps: Float): Int {
        if (!speedMps.isFinite() || speedMps <= 0f) {
            emaKmh = 0f
            return 0
        }

        val rawKmh = speedMps * MPS_TO_KMH
        if (rawKmh < stationaryDeadzoneKmh) {
            emaKmh = 0f
            return 0
        }

        val previous = emaKmh
        val filtered = if (previous == null || previous == 0f) {
            rawKmh
        } else {
            smoothingAlpha * rawKmh + (1f - smoothingAlpha) * previous
        }
        emaKmh = filtered
        return filtered.roundToInt().coerceAtLeast(0)
    }

    fun reset() {
        emaKmh = null
    }

    companion object {
        const val MPS_TO_KMH = 3.6f
    }
}
