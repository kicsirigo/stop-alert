package com.stopalert.app.domain

import kotlin.math.max
import kotlin.math.min

data class LocationSample(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val speedMps: Float?,
    val timestampMs: Long
)

data class GeofenceConfig(
    val targetLat: Double,
    val targetLon: Double,
    val radiusMeters: Double,
    val transportMode: TransportMode,
    val dynamicSpeedRadiusEnabled: Boolean = true,
    val maxAccuracyMeters: Float = 100f,
    val requiredConsecutiveFixes: Int = 2,
    val minDwellConfirmMs: Long = 3_000L,
    val snoozeDurationMs: Long = 60_000L,
    val backupInnerRadiusMeters: Double = 200.0,
    val gpsStaleThresholdMs: Long = 180_000L,
    val lowBatteryThresholdPercent: Int = 15
)

sealed interface GeofenceAction {
    data object None : GeofenceAction
    data class TriggerAlarm(val reason: TriggerReason) : GeofenceAction
}

enum class TriggerReason {
    ENTERED_ZONE,
    SNOOZE_TIMEOUT,
    ENTERED_BACKUP_INNER_ZONE
}

data class EvaluationResult(
    val accepted: Boolean,
    val distanceMeters: Double?,
    val effectiveRadiusMeters: Double,
    val etaSeconds: Long?,
    val isInsideZone: Boolean,
    val consecutiveInZoneCount: Int,
    val recommendedIntervalMs: Long,
    val action: GeofenceAction
)

data class SafetyNetStatus(
    val gpsStale: Boolean,
    val lowBattery: Boolean,
    val msSinceLastValidFix: Long
)

/**
 * Pure Kotlin state machine implementing all anti-pitfall geofencing rules:
 * - Accuracy filtering (rejects noisy fixes > maxAccuracyMeters)
 * - Dynamic speed-adjusted effective radius (prevents high-speed overshooting)
 * - Continuous inside-zone distance checks (never relies only on onEnter events)
 * - 2-consecutive-fix / dwell confirmation (eliminates single-fix GPS drift false alarms)
 * - Snooze with both time-based and closer inner-radius backup re-trigger
 * - Adaptive GPS polling intervals to preserve battery when far away
 * - Safety-net detection for lost GPS lock or low battery
 */
class GeofenceEvaluator(
    private val config: GeofenceConfig,
    startTimeMs: Long
) {
    private var lastValidFixMs: Long = startTimeMs
    private var consecutiveInsideCount: Int = 0
    private var firstInsideTimestampMs: Long? = null
    private var smoothedSpeedMps: Float? = null
    private var lastDistanceMeters: Double? = null

    private var alarmTriggered: Boolean = false
    private var snoozedUntilMs: Long? = null
    private var snoozeInnerConsecutiveCount: Int = 0

    val backupInnerRadius: Double
        get() = min(config.backupInnerRadiusMeters, config.radiusMeters * 0.4)
            .coerceAtLeast(50.0)

    fun evaluate(sample: LocationSample): EvaluationResult {
        if (sample.accuracyMeters > config.maxAccuracyMeters || sample.accuracyMeters <= 0f) {
            return EvaluationResult(
                accepted = false,
                distanceMeters = lastDistanceMeters,
                effectiveRadiusMeters = computeEffectiveRadius(smoothedSpeedMps),
                etaSeconds = lastDistanceMeters?.let { GeoMath.estimateEtaSeconds(it, smoothedSpeedMps) },
                isInsideZone = consecutiveInsideCount > 0,
                consecutiveInZoneCount = consecutiveInsideCount,
                recommendedIntervalMs = recommendIntervalMs(lastDistanceMeters, smoothedSpeedMps),
                action = GeofenceAction.None
            )
        }

        lastValidFixMs = sample.timestampMs
        updateSmoothedSpeed(sample.speedMps)

        val distance = GeoMath.distanceMeters(
            sample.latitude,
            sample.longitude,
            config.targetLat,
            config.targetLon
        )
        lastDistanceMeters = distance

        val effectiveRadius = computeEffectiveRadius(smoothedSpeedMps)
        val etaSeconds = GeoMath.estimateEtaSeconds(distance, smoothedSpeedMps)
        val inside = distance <= effectiveRadius

        if (inside) {
            consecutiveInsideCount += 1
            if (firstInsideTimestampMs == null) {
                firstInsideTimestampMs = sample.timestampMs
            }
        } else {
            consecutiveInsideCount = 0
            firstInsideTimestampMs = null
        }

        val action = determineAction(
            distance = distance,
            inside = inside,
            nowMs = sample.timestampMs
        )

        return EvaluationResult(
            accepted = true,
            distanceMeters = distance,
            effectiveRadiusMeters = effectiveRadius,
            etaSeconds = etaSeconds,
            isInsideZone = inside,
            consecutiveInZoneCount = consecutiveInsideCount,
            recommendedIntervalMs = recommendIntervalMs(distance, smoothedSpeedMps),
            action = action
        )
    }

    fun onSnooze(nowMs: Long) {
        alarmTriggered = false
        snoozedUntilMs = nowMs + config.snoozeDurationMs
        snoozeInnerConsecutiveCount = 0
    }

    fun checkSnoozeTimeout(nowMs: Long): GeofenceAction {
        val until = snoozedUntilMs ?: return GeofenceAction.None
        if (nowMs >= until && !alarmTriggered) {
            alarmTriggered = true
            snoozedUntilMs = null
            return GeofenceAction.TriggerAlarm(TriggerReason.SNOOZE_TIMEOUT)
        }
        return GeofenceAction.None
    }

    fun evaluateSafetyNet(nowMs: Long, batteryPercent: Int?): SafetyNetStatus {
        val elapsed = (nowMs - lastValidFixMs).coerceAtLeast(0L)
        val gpsStale = elapsed >= config.gpsStaleThresholdMs
        val lowBattery = batteryPercent != null && batteryPercent in 1..config.lowBatteryThresholdPercent
        return SafetyNetStatus(
            gpsStale = gpsStale,
            lowBattery = lowBattery,
            msSinceLastValidFix = elapsed
        )
    }

    private fun determineAction(distance: Double, inside: Boolean, nowMs: Long): GeofenceAction {
        if (alarmTriggered) return GeofenceAction.None

        val until = snoozedUntilMs
        if (until != null) {
            if (nowMs >= until) {
                alarmTriggered = true
                snoozedUntilMs = null
                return GeofenceAction.TriggerAlarm(TriggerReason.SNOOZE_TIMEOUT)
            }
            if (distance <= backupInnerRadius) {
                snoozeInnerConsecutiveCount += 1
                if (snoozeInnerConsecutiveCount >= config.requiredConsecutiveFixes) {
                    alarmTriggered = true
                    snoozedUntilMs = null
                    return GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_BACKUP_INNER_ZONE)
                }
            } else {
                snoozeInnerConsecutiveCount = 0
            }
            return GeofenceAction.None
        }

        if (!inside) return GeofenceAction.None

        val dwellElapsed = firstInsideTimestampMs?.let { nowMs - it } ?: 0L
        val confirmedByCount = consecutiveInsideCount >= config.requiredConsecutiveFixes
        val confirmedByDwell = consecutiveInsideCount >= 1 && dwellElapsed >= config.minDwellConfirmMs

        if (confirmedByCount || confirmedByDwell) {
            alarmTriggered = true
            return GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_ZONE)
        }
        return GeofenceAction.None
    }

    private fun updateSmoothedSpeed(rawSpeedMps: Float?) {
        if (rawSpeedMps == null || rawSpeedMps < 0f) return
        val prev = smoothedSpeedMps
        smoothedSpeedMps = if (prev == null) {
            rawSpeedMps
        } else {
            0.4f * rawSpeedMps + 0.6f * prev
        }
    }

    internal fun computeEffectiveRadius(speedMps: Float?): Double {
        if (!config.dynamicSpeedRadiusEnabled || speedMps == null || speedMps < 5f) {
            return config.radiusMeters
        }
        val leadMeters = (speedMps * config.transportMode.speedLeadSeconds).toDouble()
            .coerceAtMost(1500.0)
        return max(config.radiusMeters, config.radiusMeters + leadMeters)
    }

    internal fun recommendIntervalMs(distanceMeters: Double?, speedMps: Float?): Long {
        if (distanceMeters == null) return 5_000L
        val distanceToBoundary = (distanceMeters - config.radiusMeters).coerceAtLeast(0.0)
        val fastMoving = (speedMps ?: 0f) >= 15f // >= 54 km/h
        return when {
            distanceToBoundary <= 1_000.0 -> 1_500L
            distanceToBoundary <= 3_000.0 -> if (fastMoving) 2_500L else 5_000L
            distanceToBoundary <= 8_000.0 -> if (fastMoving) 5_000L else 10_000L
            else -> if (fastMoving) 10_000L else 15_000L
        }
    }
}
