package com.adas.assistant.core.preferences

import android.content.Context
import android.content.SharedPreferences
import com.adas.assistant.core.model.DashcamBitrateQuality
import com.adas.assistant.core.model.DashcamConfig
import com.adas.assistant.core.model.DashcamFps
import com.adas.assistant.core.model.DashcamLoopDuration
import com.adas.assistant.core.model.DashcamRecordMode
import com.adas.assistant.core.model.DashcamResolution
import com.adas.assistant.core.model.DashcamStorageLimit

data class PersistedAdasSettings(
    val isLaneTrackingEnabled: Boolean = true,
    val isTrafficSignEnabled: Boolean = true,
    val isAudioAlertsEnabled: Boolean = true,
    val isDebugOverlayEnabled: Boolean = false,
    val isSupervisorEnabled: Boolean = true,
    val calibratedLaneCenterX: Float = DEFAULT_LANE_CENTER_X,
    val hasSavedLaneCalibration: Boolean = false,
    val dashcamConfig: DashcamConfig = DashcamConfig()
) {
    companion object {
        const val DEFAULT_LANE_CENTER_X = 0.50f
        const val MIN_LANE_CENTER_X = 0.36f
        const val MAX_LANE_CENTER_X = 0.64f
    }
}

interface AdasSettingsStore {
    fun loadSettings(): PersistedAdasSettings
    fun setLaneTrackingEnabled(enabled: Boolean)
    fun setTrafficSignEnabled(enabled: Boolean)
    fun setAudioAlertsEnabled(enabled: Boolean)
    fun setDebugOverlayEnabled(enabled: Boolean)
    fun setSupervisorEnabled(enabled: Boolean)
    fun saveCalibratedLaneCenter(centerX: Float, hasSavedCalibration: Boolean)
    fun saveDashcamConfig(config: DashcamConfig)
}

class AdasPreferencesManager(
    private val prefs: SharedPreferences
) : AdasSettingsStore {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    override fun loadSettings(): PersistedAdasSettings {
        val rawCenter = prefs.getFloat(
            KEY_CALIBRATED_LANE_CENTER_X,
            PersistedAdasSettings.DEFAULT_LANE_CENTER_X
        )
        val clampedCenter = rawCenter.coerceIn(
            PersistedAdasSettings.MIN_LANE_CENTER_X,
            PersistedAdasSettings.MAX_LANE_CENTER_X
        )

        val dashcamConfig = DashcamConfig(
            resolution = enumOrDefault(
                prefs.getString(KEY_DASHCAM_RESOLUTION, null),
                DashcamResolution.FHD_1080P
            ),
            fps = enumOrDefault(
                prefs.getString(KEY_DASHCAM_FPS, null),
                DashcamFps.FPS_30
            ),
            bitrateQuality = enumOrDefault(
                prefs.getString(KEY_DASHCAM_BITRATE, null),
                DashcamBitrateQuality.BALANCED
            ),
            recordMode = enumOrDefault(
                prefs.getString(KEY_DASHCAM_MODE, null),
                DashcamRecordMode.MANUAL
            ),
            loopDuration = enumOrDefault(
                prefs.getString(KEY_DASHCAM_LOOP_DURATION, null),
                DashcamLoopDuration.MIN_3
            ),
            storageLimit = enumOrDefault(
                prefs.getString(KEY_DASHCAM_STORAGE_LIMIT, null),
                DashcamStorageLimit.GB_2
            ),
            isStampEnabled = prefs.getBoolean(KEY_DASHCAM_STAMP_ENABLED, true),
            isAudioEnabled = prefs.getBoolean(KEY_DASHCAM_AUDIO_ENABLED, false)
        )

        return PersistedAdasSettings(
            isLaneTrackingEnabled = prefs.getBoolean(KEY_LANE_TRACKING_ENABLED, true),
            isTrafficSignEnabled = prefs.getBoolean(KEY_TRAFFIC_SIGN_ENABLED, true),
            isAudioAlertsEnabled = prefs.getBoolean(KEY_AUDIO_ALERTS_ENABLED, true),
            isDebugOverlayEnabled = prefs.getBoolean(KEY_DEBUG_OVERLAY_ENABLED, false),
            isSupervisorEnabled = prefs.getBoolean(KEY_SUPERVISOR_ENABLED, true),
            calibratedLaneCenterX = clampedCenter,
            hasSavedLaneCalibration = prefs.getBoolean(KEY_HAS_SAVED_LANE_CALIBRATION, false),
            dashcamConfig = dashcamConfig
        )
    }

    override fun setLaneTrackingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LANE_TRACKING_ENABLED, enabled).apply()
    }

    override fun setTrafficSignEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRAFFIC_SIGN_ENABLED, enabled).apply()
    }

    override fun setAudioAlertsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUDIO_ALERTS_ENABLED, enabled).apply()
    }

    override fun setDebugOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEBUG_OVERLAY_ENABLED, enabled).apply()
    }

    override fun setSupervisorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SUPERVISOR_ENABLED, enabled).apply()
    }

    override fun saveCalibratedLaneCenter(centerX: Float, hasSavedCalibration: Boolean) {
        val clamped = centerX.coerceIn(
            PersistedAdasSettings.MIN_LANE_CENTER_X,
            PersistedAdasSettings.MAX_LANE_CENTER_X
        )
        prefs.edit()
            .putFloat(KEY_CALIBRATED_LANE_CENTER_X, clamped)
            .putBoolean(KEY_HAS_SAVED_LANE_CALIBRATION, hasSavedCalibration)
            .apply()
    }

    override fun saveDashcamConfig(config: DashcamConfig) {
        prefs.edit()
            .putString(KEY_DASHCAM_RESOLUTION, config.resolution.name)
            .putString(KEY_DASHCAM_FPS, config.fps.name)
            .putString(KEY_DASHCAM_BITRATE, config.bitrateQuality.name)
            .putString(KEY_DASHCAM_MODE, config.recordMode.name)
            .putString(KEY_DASHCAM_LOOP_DURATION, config.loopDuration.name)
            .putString(KEY_DASHCAM_STORAGE_LIMIT, config.storageLimit.name)
            .putBoolean(KEY_DASHCAM_STAMP_ENABLED, config.isStampEnabled)
            .putBoolean(KEY_DASHCAM_AUDIO_ENABLED, config.isAudioEnabled)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        private const val PREFS_NAME = "adas_hud_v2_prefs"
        private const val KEY_LANE_TRACKING_ENABLED = "lane_tracking_enabled"
        private const val KEY_TRAFFIC_SIGN_ENABLED = "traffic_sign_enabled"
        private const val KEY_AUDIO_ALERTS_ENABLED = "audio_alerts_enabled"
        private const val KEY_DEBUG_OVERLAY_ENABLED = "debug_overlay_enabled"
        private const val KEY_SUPERVISOR_ENABLED = "supervisor_auto_heal_enabled"
        private const val KEY_CALIBRATED_LANE_CENTER_X = "calibrated_lane_center_x"
        private const val KEY_HAS_SAVED_LANE_CALIBRATION = "has_saved_lane_calibration"

        private const val KEY_DASHCAM_RESOLUTION = "dashcam_resolution"
        private const val KEY_DASHCAM_FPS = "dashcam_fps"
        private const val KEY_DASHCAM_BITRATE = "dashcam_bitrate_quality"
        private const val KEY_DASHCAM_MODE = "dashcam_record_mode"
        private const val KEY_DASHCAM_LOOP_DURATION = "dashcam_loop_duration"
        private const val KEY_DASHCAM_STORAGE_LIMIT = "dashcam_storage_limit"
        private const val KEY_DASHCAM_STAMP_ENABLED = "dashcam_stamp_enabled"
        private const val KEY_DASHCAM_AUDIO_ENABLED = "dashcam_audio_enabled"
    }
}
