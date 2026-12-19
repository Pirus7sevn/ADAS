package com.adas.assistant.core.audio

import com.adas.assistant.core.model.AlertType

/**
 * Thread-safe per-alert-group cooldown & smart FCW escalation manager:
 * - FCW (Forward Collision):
 *     * Triggers 1 immediate tone upon entering close-following danger.
 *     * If vehicle remains at steady following distance, waits >= 5.0s before repeating.
 *     * Escalates to 2.0s repeat ONLY if distance drops < 7.0m (critical) or narrows > 2.5m rapidly.
 * - LDW (Left/Right Lane Departure shared): >= 2.6s cooldown.
 * - TSR (Overspeed): immediate 1st beep on exceedance, then >= 6.0s while continuing.
 */
class AlertCooldownTracker(
    private val cooldownMs: Long = 3_500L,
    private val cooldownOverridesByType: Map<AlertType, Long> = emptyMap(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lastTriggeredByGroup = mutableMapOf<AlertType, Long>()

    private var isFcwEpisodeActive: Boolean = false
    private var lastFcwAlertMs: Long = -10_000L
    private var lastFcwAlertDistanceM: Float = Float.POSITIVE_INFINITY
    private var fcwClearSinceMs: Long = -1L

    @Synchronized
    fun shouldTrigger(type: AlertType): Boolean {
        if (type == AlertType.NONE) return false
        val groupKey = normalizeGroup(type)
        val effectiveCooldownMs = cooldownOverridesByType[groupKey] ?: cooldownMs
        val now = clockMs()
        val lastTime = lastTriggeredByGroup[groupKey]
        if (lastTime != null && (now - lastTime) < effectiveCooldownMs) {
            return false
        }
        lastTriggeredByGroup[groupKey] = now
        return true
    }

    /**
     * State-change + distance-escalation gate for Forward Collision Warning (FCW).
     */
    @Synchronized
    fun shouldTriggerFcwWithEscalation(distanceMeters: Float?): Boolean {
        val dist = distanceMeters ?: return shouldTrigger(AlertType.FORWARD_COLLISION)
        val now = clockMs()
        fcwClearSinceMs = -1L

        if (!isFcwEpisodeActive) {
            if ((now - lastFcwAlertMs) < MIN_FCW_REENTRY_GAP_MS) {
                return false
            }
            isFcwEpisodeActive = true
            lastFcwAlertMs = now
            lastFcwAlertDistanceM = dist
            lastTriggeredByGroup[AlertType.FORWARD_COLLISION] = now
            return true
        }

        val elapsedMs = now - lastFcwAlertMs
        val isCriticalDistance = dist < FCW_CRITICAL_DISTANCE_METERS
        val narrowedRapidly = (lastFcwAlertDistanceM - dist) > FCW_RAPID_CLOSING_DELTA_METERS
        val requiredIntervalMs = if (isCriticalDistance || narrowedRapidly) {
            FCW_ESCALATED_COOLDOWN_MS
        } else {
            FCW_STEADY_COOLDOWN_MS
        }

        if (elapsedMs < requiredIntervalMs) {
            return false
        }

        lastFcwAlertMs = now
        lastFcwAlertDistanceM = dist
        lastTriggeredByGroup[AlertType.FORWARD_COLLISION] = now
        return true
    }

    @Synchronized
    fun onFcwDangerCleared() {
        if (!isFcwEpisodeActive) return
        val now = clockMs()
        if (fcwClearSinceMs < 0L) {
            fcwClearSinceMs = now
        } else if ((now - fcwClearSinceMs) >= FCW_CLEAR_REARM_MS) {
            isFcwEpisodeActive = false
            fcwClearSinceMs = -1L
            lastFcwAlertDistanceM = Float.POSITIVE_INFINITY
        }
    }

    @Synchronized
    fun clearCooldown(type: AlertType) {
        if (type == AlertType.NONE) return
        val normalized = normalizeGroup(type)
        lastTriggeredByGroup.remove(normalized)
        if (normalized == AlertType.FORWARD_COLLISION) {
            isFcwEpisodeActive = false
            fcwClearSinceMs = -1L
            lastFcwAlertDistanceM = Float.POSITIVE_INFINITY
        }
    }

    @Synchronized
    fun reset() {
        lastTriggeredByGroup.clear()
        isFcwEpisodeActive = false
        lastFcwAlertMs = -10_000L
        lastFcwAlertDistanceM = Float.POSITIVE_INFINITY
        fcwClearSinceMs = -1L
    }

    private fun normalizeGroup(type: AlertType): AlertType {
        return when (type) {
            AlertType.LANE_DEPARTURE_RIGHT -> AlertType.LANE_DEPARTURE_LEFT
            else -> type
        }
    }

    companion object {
        const val FCW_STEADY_COOLDOWN_MS = 5_200L
        const val FCW_ESCALATED_COOLDOWN_MS = 2_000L
        const val MIN_FCW_REENTRY_GAP_MS = 1_500L
        const val FCW_CLEAR_REARM_MS = 1_100L
        const val FCW_CRITICAL_DISTANCE_METERS = 7.0f
        const val FCW_RAPID_CLOSING_DELTA_METERS = 2.5f

        const val LDW_COOLDOWN_MS = 2_600L
        const val OVERSPEED_COOLDOWN_MS = 6_000L

        fun withDrivingDefaults(
            clockMs: () -> Long = { System.currentTimeMillis() }
        ): AlertCooldownTracker {
            return AlertCooldownTracker(
                cooldownMs = 2_600L,
                cooldownOverridesByType = mapOf(
                    AlertType.FORWARD_COLLISION to FCW_STEADY_COOLDOWN_MS,
                    AlertType.LANE_DEPARTURE_LEFT to LDW_COOLDOWN_MS,
                    AlertType.OVERSPEED to OVERSPEED_COOLDOWN_MS
                ),
                clockMs = clockMs
            )
        }
    }
}
