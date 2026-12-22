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
    val dynamicSpeedRadiusEnabled: Boolean = false,
    val maxAccuracyMeters: Float = 100f,
    val undergroundMaxAccuracyMeters: Float = 450f,
    val requiredConsecutiveFixes: Int = 2,
    val minDwellConfirmMs: Long = 3_000L,
    val snoozeDurationMs: Long = 60_000L,
    val backupInnerRadiusMeters: Double = 200.0,
    val backupTimerMs: Long? = null,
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
    ENTERED_BACKUP_INNER_ZONE,
    BACKUP_TIMER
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
    private var lastPreciseFixMs: Long = startTimeMs
    private var consecutiveInsideCount: Int = 0
    private var firstInsideTimestampMs: Long? = null
    private var smoothedSpeedMps: Float? = null
    private var smoothedClosingSpeedMps: Float? = null
    private var lastApproachTimeMs: Long? = null
    private var lastDistanceMeters: Double? = null
    private val distanceWindow = ArrayDeque<Pair<Long, Double>>()

    private var alarmTriggered: Boolean = false
    private var snoozedUntilMs: Long? = null
    private var snoozeInnerConsecutiveCount: Int = 0
    private var backupDeadlineMs: Long? = config.backupTimerMs?.takeIf { it > 0L }?.let { startTimeMs + it }

    val backupInnerRadius: Double
        get() = min(config.backupInnerRadiusMeters, config.radiusMeters * 0.4)
            .coerceAtLeast(50.0)

    fun evaluate(sample: LocationSample): EvaluationResult {
        val allowUndergroundFix = config.transportMode == TransportMode.TRAM_METRO ||
            (sample.timestampMs - lastPreciseFixMs) >= UNDERGROUND_FALLBACK_DELAY_MS
        val effectiveMaxAccuracy = if (allowUndergroundFix) {
            max(config.maxAccuracyMeters, config.undergroundMaxAccuracyMeters)
        } else {
            config.maxAccuracyMeters
        }

        if (sample.accuracyMeters > effectiveMaxAccuracy || sample.accuracyMeters <= 0f) {
            return EvaluationResult(
                accepted = false,
                distanceMeters = lastDistanceMeters,
                effectiveRadiusMeters = computeEffectiveRadius(smoothedSpeedMps),
                etaSeconds = computeEtaSeconds(lastDistanceMeters, computeEffectiveRadius(smoothedSpeedMps), sample.timestampMs),
                isInsideZone = consecutiveInsideCount > 0,
                consecutiveInZoneCount = consecutiveInsideCount,
                recommendedIntervalMs = recommendIntervalMs(lastDistanceMeters, smoothedSpeedMps),
                action = GeofenceAction.None
            )
        }

        lastValidFixMs = sample.timestampMs
        if (sample.accuracyMeters <= config.maxAccuracyMeters) {
            lastPreciseFixMs = sample.timestampMs
        }
        updateSmoothedSpeed(sample.speedMps)

        val distance = GeoMath.distanceMeters(
            sample.latitude,
            sample.longitude,
            config.targetLat,
            config.targetLon
        )
        lastDistanceMeters = distance
        updateClosingSpeed(sample.timestampMs, distance)

        val effectiveRadius = computeEffectiveRadius(smoothedSpeedMps)
        val etaSeconds = computeEtaSeconds(distance, effectiveRadius, sample.timestampMs)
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
        backupDeadlineMs = null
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

    fun checkBackupTimer(nowMs: Long): GeofenceAction {
        val deadline = backupDeadlineMs ?: return GeofenceAction.None
        if (nowMs >= deadline && !alarmTriggered) {
            alarmTriggered = true
            backupDeadlineMs = null
            return GeofenceAction.TriggerAlarm(TriggerReason.BACKUP_TIMER)
        }
        return GeofenceAction.None
    }

    fun remainingBackupTimerSeconds(nowMs: Long): Long? {
        val deadline = backupDeadlineMs ?: return null
        if (alarmTriggered) return null
        return ((deadline - nowMs).coerceAtLeast(0L) + 999L) / 1000L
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
            0.3f * rawSpeedMps + 0.7f * prev
        }
    }

    private fun updateClosingSpeed(nowMs: Long, distanceMeters: Double) {
        distanceWindow.addLast(nowMs to distanceMeters)
        while (distanceWindow.size > 2 && (nowMs - distanceWindow.first().first) > ETA_WINDOW_MS) {
            distanceWindow.removeFirst()
        }

        val oldest = distanceWindow.firstOrNull() ?: return
        val elapsedSec = (nowMs - oldest.first) / 1000.0
        if (elapsedSec < ETA_MIN_WINDOW_SEC) return

        val deltaMeters = oldest.second - distanceMeters
        val rawClosing = (deltaMeters / elapsedSec).toFloat()

        when {
            rawClosing >= 0.6f -> {
                val prev = smoothedClosingSpeedMps
                smoothedClosingSpeedMps = if (prev == null) {
                    rawClosing
                } else {
                    0.25f * rawClosing + 0.75f * prev
                }
                lastApproachTimeMs = nowMs
            }
            rawClosing <= -0.8f -> {
                // Moving away from target
                smoothedClosingSpeedMps = null
                lastApproachTimeMs = null
            }
            else -> {
                // Briefly stopped at a traffic light / bus stop: keep previous ETA up to 90s
                val lastApproach = lastApproachTimeMs
                if (lastApproach != null && (nowMs - lastApproach) > ETA_HOLD_STALE_MS) {
                    smoothedClosingSpeedMps = null
                }
            }
        }
    }

    private fun computeEtaSeconds(distanceMeters: Double?, effectiveRadius: Double, nowMs: Long): Long? {
        if (distanceMeters == null) return null
        val remaining = (distanceMeters - effectiveRadius).coerceAtLeast(0.0)
        if (remaining <= 0.0) return 0L

        val closing = smoothedClosingSpeedMps
        if (closing != null && closing >= 0.6f) {
            return GeoMath.estimateEtaSeconds(remaining, closing)
        }

        // Initial warm-up (< 15s) before closing-rate window is populated: detour-adjusted speed
        val oldest = distanceWindow.firstOrNull()
        val windowElapsedSec = if (oldest != null) (nowMs - oldest.first) / 1000.0 else 0.0
        if (windowElapsedSec < ETA_MIN_WINDOW_SEC) {
            val fallbackSpeed = smoothedSpeedMps?.div(ROAD_DETOUR_FACTOR)
            return GeoMath.estimateEtaSeconds(remaining, fallbackSpeed)
        }
        return null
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

    companion object {
        private const val UNDERGROUND_FALLBACK_DELAY_MS = 25_000L
        private const val ETA_WINDOW_MS = 60_000L
        private const val ETA_MIN_WINDOW_SEC = 15.0
        private const val ETA_HOLD_STALE_MS = 90_000L
        private const val ROAD_DETOUR_FACTOR = 1.25f

        /**
         * Suggests a Budapest Metro backup timer in minutes based on straight-line distance
         * (~30 km/h stop-inclusive average speed), clamped to 2..45 minutes.
         */
        fun suggestMetroBackupMinutes(distanceMeters: Double): Int {
            val minutes = (distanceMeters / 500.0).toInt() // 500 m/min = 30 km/h
            return minutes.coerceIn(2, 45)
        }
    }
}
