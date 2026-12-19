package com.adas.assistant.core.di

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.adas.assistant.core.audio.AlertSoundManager
import com.adas.assistant.core.preferences.AdasPreferencesManager
import com.adas.assistant.location.SpeedLocationTracker
import com.adas.assistant.ui.AdasViewModel
import com.adas.assistant.vision.lane.LaneDetector
import com.adas.assistant.vision.sign.SpeedSignDetector
import com.adas.assistant.vision.vehicle.DistanceEstimator
import com.adas.assistant.vision.vehicle.VehicleDetector

class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    val locationTracker: SpeedLocationTracker by lazy {
        SpeedLocationTracker(appContext)
    }

    val soundManager: AlertSoundManager by lazy {
        AlertSoundManager(appContext)
    }

    val preferencesManager: AdasPreferencesManager by lazy {
        AdasPreferencesManager(appContext)
    }

    val distanceEstimator: DistanceEstimator by lazy {
        DistanceEstimator()
    }

    fun createVehicleDetector(): VehicleDetector {
        return VehicleDetector(
            context = appContext,
            distanceEstimator = distanceEstimator
        )
    }

    fun createLaneDetector(): LaneDetector {
        return LaneDetector()
    }

    fun createSpeedSignDetector(): SpeedSignDetector {
        return SpeedSignDetector()
    }

    fun viewModelFactory(): ViewModelProvider.Factory {
        return object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                if (modelClass.isAssignableFrom(AdasViewModel::class.java)) {
                    return AdasViewModel(
                        locationTracker = locationTracker,
                        soundManager = soundManager,
                        vehicleDetector = createVehicleDetector(),
                        laneDetector = createLaneDetector(),
                        speedSignDetector = createSpeedSignDetector(),
                        settingsStore = preferencesManager,
                        appContext = appContext
                    ) as T
                }
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
        }
    }
}
