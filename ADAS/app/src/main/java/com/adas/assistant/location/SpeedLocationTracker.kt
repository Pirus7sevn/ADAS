package com.adas.assistant.location

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import com.adas.assistant.core.model.GpsSignalState
import com.adas.assistant.core.model.SpeedTelemetry
import com.adas.assistant.core.permissions.PermissionUtils
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class SpeedLocationTracker(context: Context) {

    private val appContext = context.applicationContext
    private val fusedClient = LocationServices.getFusedLocationProviderClient(appContext)
    private val speedFilter = SpeedFilter()

    @SuppressLint("MissingPermission")
    fun observeSpeed(): Flow<SpeedTelemetry> = callbackFlow {
        if (!PermissionUtils.hasLocationPermission(appContext)) {
            trySend(SpeedTelemetry(signalState = GpsSignalState.PERMISSION_MISSING))
            close()
            return@callbackFlow
        }

        speedFilter.reset()
        trySend(SpeedTelemetry(signalState = GpsSignalState.SEARCHING))

        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            UPDATE_INTERVAL_MS
        )
            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
            .setWaitForAccurateLocation(false)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val location = result.lastLocation ?: return
                val rawMps = if (location.hasSpeed()) location.speed else 0f
                val filteredKmh = speedFilter.update(rawMps)
                val speedAcc = if (location.hasSpeedAccuracy()) {
                    location.speedAccuracyMetersPerSecond
                } else {
                    null
                }
                trySend(
                    SpeedTelemetry(
                        speedKmh = filteredKmh,
                        rawSpeedMps = rawMps,
                        accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                        speedAccuracyMps = speedAcc,
                        signalState = GpsSignalState.ACTIVE,
                        isSimulated = false
                    )
                )
            }

            override fun onLocationAvailability(availability: LocationAvailability) {
                if (!availability.isLocationAvailable) {
                    speedFilter.reset()
                    trySend(
                        SpeedTelemetry(
                            speedKmh = 0,
                            signalState = GpsSignalState.UNAVAILABLE,
                            isSimulated = false
                        )
                    )
                }
            }
        }

        try {
            fusedClient.requestLocationUpdates(
                request,
                callback,
                Looper.getMainLooper()
            ).addOnFailureListener {
                trySend(SpeedTelemetry(signalState = GpsSignalState.UNAVAILABLE))
            }
        } catch (_: SecurityException) {
            trySend(SpeedTelemetry(signalState = GpsSignalState.PERMISSION_MISSING))
        }

        awaitClose {
            fusedClient.removeLocationUpdates(callback)
        }
    }

    companion object {
        private const val UPDATE_INTERVAL_MS = 500L
        private const val MIN_UPDATE_INTERVAL_MS = 250L
    }
}
