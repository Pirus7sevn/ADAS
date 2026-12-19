package com.adas.assistant.core.audio

import com.adas.assistant.core.model.AlertType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertCooldownTrackerTest {

    @Test
    fun `none alert type never triggers`() {
        val tracker = AlertCooldownTracker(cooldownMs = 3_000L) { 1_000L }
        assertFalse(tracker.shouldTrigger(AlertType.NONE))
    }

    @Test
    fun `same alert type is blocked inside cooldown window and allowed afterwards`() {
        var nowMs = 10_000L
        val tracker = AlertCooldownTracker(cooldownMs = 3_000L) { nowMs }

        assertTrue(tracker.shouldTrigger(AlertType.OVERSPEED))

        nowMs += 1_500L
        assertFalse(tracker.shouldTrigger(AlertType.OVERSPEED))

        // Different alert type should still trigger independently
        assertTrue(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_LEFT))

        nowMs += 2_000L // total elapsed for OVERSPEED: 3_500ms >= 3_000ms
        assertTrue(tracker.shouldTrigger(AlertType.OVERSPEED))
    }

    @Test
    fun `left and right lane departures share cooldown window`() {
        var nowMs = 5_000L
        val tracker = AlertCooldownTracker(cooldownMs = 3_000L) { nowMs }

        assertTrue(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_LEFT))

        nowMs += 1_000L
        assertFalse(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_RIGHT))

        nowMs += 2_500L
        assertTrue(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_RIGHT))
    }

    @Test
    fun `driving defaults enforce FCW 5s steady hold 2s critical escalation 2_6s LDW and 6s overspeed`() {
        var nowMs = 20_000L
        val tracker = AlertCooldownTracker.withDrivingDefaults { nowMs }

        // FCW 1st entry at 12.0m triggers immediately
        assertTrue(tracker.shouldTriggerFcwWithEscalation(12.0f))

        // Steady following at ~11.6m does NOT spam at 1.8s or 4.5s; waits >= 5.2s
        nowMs += 1_800L
        assertFalse(tracker.shouldTriggerFcwWithEscalation(11.6f))
        nowMs += 2_700L // 4_500ms < 5_200ms
        assertFalse(tracker.shouldTriggerFcwWithEscalation(11.4f))
        nowMs += 800L // 5_300ms >= 5_200ms -> steady reminder fires
        assertTrue(tracker.shouldTriggerFcwWithEscalation(11.4f))

        // Rapid closing (> 2.5m drop: 11.4m -> 8.4m) escalates to 2.0s repeat
        nowMs += 2_100L
        assertTrue(tracker.shouldTriggerFcwWithEscalation(8.4f))

        // Critical distance (< 7.0m: 6.4m) also escalates to 2.0s repeat
        nowMs += 2_050L
        assertTrue(tracker.shouldTriggerFcwWithEscalation(6.4f))

        // LDW: >= 2.5s cooldown (2_600ms)
        assertTrue(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_LEFT))
        nowMs += 2_100L
        assertFalse(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_RIGHT))
        nowMs += 600L // 2_700ms >= 2_600ms
        assertTrue(tracker.shouldTrigger(AlertType.LANE_DEPARTURE_RIGHT))

        // Overspeed: immediate 1st beep, blocked inside 6s, repeats at 6s, and immediate after clearCooldown
        assertTrue(tracker.shouldTrigger(AlertType.OVERSPEED))
        nowMs += 4_500L
        assertFalse(tracker.shouldTrigger(AlertType.OVERSPEED))
        nowMs += 1_600L // 6_100ms >= 6_000ms
        assertTrue(tracker.shouldTrigger(AlertType.OVERSPEED))

        nowMs += 2_000L
        tracker.clearCooldown(AlertType.OVERSPEED)
        assertTrue(tracker.shouldTrigger(AlertType.OVERSPEED))
    }
}
