package com.stopalert.app.service

import com.stopalert.app.domain.GeoPoint
import com.stopalert.app.domain.TransportMode
import com.stopalert.app.domain.TriggerReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveTarget(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double,
    val transportMode: TransportMode,
    val vibrationOnly: Boolean,
    val dynamicSpeedRadiusEnabled: Boolean,
    val snoozeDurationSeconds: Int,
    val backupInnerRadiusMeters: Int,
    val maxAccuracyMeters: Float,
    val backupTimerMinutes: Int? = null
)

sealed interface TrackingState {
    data object Idle : TrackingState

    data class Armed(
        val target: ActiveTarget,
        val userLocation: GeoPoint? = null,
        val distanceMeters: Double? = null,
        val effectiveRadiusMeters: Double = target.radiusMeters,
        val etaSeconds: Long? = null,
        val accuracyMeters: Float? = null,
        val isSnoozed: Boolean = false,
        val backupInnerRadiusMeters: Double? = null,
        val backupTimerRemainingSeconds: Long? = null,
        val gpsStaleWarning: Boolean = false,
        val lowBatteryWarning: Boolean = false
    ) : TrackingState

    data class Ringing(
        val target: ActiveTarget,
        val distanceMeters: Double?,
        val reason: TriggerReason?,
        val isTestAlarm: Boolean
    ) : TrackingState
}

object TrackingStateHolder {
    private val _state = MutableStateFlow<TrackingState>(TrackingState.Idle)
    val state: StateFlow<TrackingState> = _state.asStateFlow()

    fun update(newState: TrackingState) {
        _state.value = newState
    }
}
