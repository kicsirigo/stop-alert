package com.stopalert.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeofenceEvaluatorTest {

    private val targetLat = 48.2082
    private val targetLon = 16.3738

    private fun baseConfig(
        radiusMeters: Double = 500.0,
        mode: TransportMode = TransportMode.BUS,
        dynamicSpeed: Boolean = false
    ) = GeofenceConfig(
        targetLat = targetLat,
        targetLon = targetLon,
        radiusMeters = radiusMeters,
        transportMode = mode,
        dynamicSpeedRadiusEnabled = dynamicSpeed,
        maxAccuracyMeters = 100f,
        requiredConsecutiveFixes = 2,
        minDwellConfirmMs = 3_000L,
        snoozeDurationMs = 60_000L,
        backupInnerRadiusMeters = 200.0,
        gpsStaleThresholdMs = 180_000L,
        lowBatteryThresholdPercent = 15
    )

    @Test
    fun ignoresInaccurateFixes() {
        val evaluator = GeofenceEvaluator(baseConfig(), startTimeMs = 0L)
        val noisy = LocationSample(targetLat, targetLon, accuracyMeters = 180f, speedMps = 5f, timestampMs = 1_000L)
        val res = evaluator.evaluate(noisy)
        assertFalse(res.accepted)
        assertEquals(GeofenceAction.None, res.action)
    }

    @Test
    fun requiresTwoConsecutiveFixesToEliminateDrift() {
        val evaluator = GeofenceEvaluator(baseConfig(), startTimeMs = 0L)

        // First fix inside zone -> should NOT trigger yet
        val first = evaluator.evaluate(
            LocationSample(targetLat, targetLon, accuracyMeters = 15f, speedMps = 5f, timestampMs = 1_000L)
        )
        assertTrue(first.accepted)
        assertTrue(first.isInsideZone)
        assertEquals(1, first.consecutiveInZoneCount)
        assertEquals(GeofenceAction.None, first.action)

        // Second consecutive fix inside zone -> triggers alarm
        val second = evaluator.evaluate(
            LocationSample(targetLat, targetLon, accuracyMeters = 12f, speedMps = 5f, timestampMs = 2_000L)
        )
        assertEquals(GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_ZONE), second.action)
    }

    @Test
    fun resetsConsecutiveCountWhenOutsideZone() {
        val evaluator = GeofenceEvaluator(baseConfig(radiusMeters = 500.0), startTimeMs = 0L)

        // Single noisy spike inside
        evaluator.evaluate(LocationSample(targetLat, targetLon, 20f, 0f, 1_000L))
        // Next fix ~1.1 km away (outside)
        val outside = evaluator.evaluate(LocationSample(targetLat + 0.01, targetLon, 20f, 0f, 2_000L))
        assertFalse(outside.isInsideZone)
        assertEquals(0, outside.consecutiveInZoneCount)

        // Another single fix inside should still not trigger
        val singleAgain = evaluator.evaluate(LocationSample(targetLat, targetLon, 20f, 0f, 3_000L))
        assertEquals(GeofenceAction.None, singleAgain.action)
    }

    @Test
    fun dynamicSpeedRadiusExpandsAtHighwaySpeed() {
        val evaluator = GeofenceEvaluator(
            baseConfig(radiusMeters = 1000.0, mode = TransportMode.CAR, dynamicSpeed = true),
            startTimeMs = 0L
        )
        // 30 m/s (~108 km/h) * 20s = +600m => effective radius 1600m
        // Place user ~1350m away (~0.0121 deg lat)
        val farLat = targetLat + 0.0121
        val r1 = evaluator.evaluate(LocationSample(farLat, targetLon, 15f, 30f, 1_000L))
        assertTrue(r1.effectiveRadiusMeters >= 1500.0)
        assertTrue(r1.isInsideZone)

        val r2 = evaluator.evaluate(LocationSample(farLat, targetLon, 15f, 30f, 2_000L))
        assertEquals(GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_ZONE), r2.action)
    }

    @Test
    fun snoozeRetriggersOnTimeoutOrInnerBackupRadius() {
        val evaluator = GeofenceEvaluator(baseConfig(radiusMeters = 1000.0), startTimeMs = 0L)

        // Trigger initial alarm at ~400m away
        val midLat = targetLat + 0.0036
        evaluator.evaluate(LocationSample(midLat, targetLon, 10f, 5f, 1_000L))
        val triggered = evaluator.evaluate(LocationSample(midLat, targetLon, 10f, 5f, 2_000L))
        assertEquals(GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_ZONE), triggered.action)

        // Snooze at t = 2_000ms (backup timeout = 62_000ms, inner radius = 200m)
        evaluator.onSnooze(2_000L)
        assertEquals(GeofenceAction.None, evaluator.checkSnoozeTimeout(30_000L))

        // Enter inner 200m radius with 2 consecutive fixes
        val inner1 = evaluator.evaluate(LocationSample(targetLat + 0.0005, targetLon, 10f, 5f, 31_000L))
        assertEquals(GeofenceAction.None, inner1.action)
        val inner2 = evaluator.evaluate(LocationSample(targetLat + 0.0004, targetLon, 10f, 5f, 32_000L))
        assertEquals(GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_BACKUP_INNER_ZONE), inner2.action)
    }

    @Test
    fun snoozeRetriggersOnTimeoutWhenStillOutsideInnerRadius() {
        val evaluator = GeofenceEvaluator(baseConfig(radiusMeters = 1000.0), startTimeMs = 0L)
        evaluator.evaluate(LocationSample(targetLat, targetLon, 10f, 5f, 1_000L))
        evaluator.evaluate(LocationSample(targetLat, targetLon, 10f, 5f, 2_000L))

        evaluator.onSnooze(2_000L)
        assertEquals(GeofenceAction.None, evaluator.checkSnoozeTimeout(61_999L))
        assertEquals(
            GeofenceAction.TriggerAlarm(TriggerReason.SNOOZE_TIMEOUT),
            evaluator.checkSnoozeTimeout(62_000L)
        )
    }

    @Test
    fun safetyNetDetectsStaleGpsAndLowBattery() {
        val evaluator = GeofenceEvaluator(baseConfig(), startTimeMs = 0L)

        val healthy = evaluator.evaluateSafetyNet(nowMs = 60_000L, batteryPercent = 50)
        assertFalse(healthy.gpsStale)
        assertFalse(healthy.lowBattery)

        val warning = evaluator.evaluateSafetyNet(nowMs = 200_000L, batteryPercent = 12)
        assertTrue(warning.gpsStale)
        assertTrue(warning.lowBattery)
    }

    @Test
    fun adaptiveIntervalStepsDownAsUserApproaches() {
        val evaluator = GeofenceEvaluator(baseConfig(radiusMeters = 500.0), startTimeMs = 0L)
        val farInterval = evaluator.recommendIntervalMs(distanceMeters = 15_000.0, speedMps = 10f)
        val nearInterval = evaluator.recommendIntervalMs(distanceMeters = 900.0, speedMps = 10f)
        assertTrue(farInterval > nearInterval)
        assertEquals(1_500L, nearInterval)
    }

    @Test
    fun metroModeAcceptsUndergroundNetworkFixesUpTo450m() {
        val evaluator = GeofenceEvaluator(
            baseConfig(radiusMeters = 500.0, mode = TransportMode.TRAM_METRO),
            startTimeMs = 0L
        )
        val underground1 = evaluator.evaluate(
            LocationSample(targetLat, targetLon, accuracyMeters = 320f, speedMps = null, timestampMs = 1_000L)
        )
        assertTrue(underground1.accepted)
        assertEquals(GeofenceAction.None, underground1.action)

        val underground2 = evaluator.evaluate(
            LocationSample(targetLat, targetLon, accuracyMeters = 350f, speedMps = null, timestampMs = 3_000L)
        )
        assertEquals(GeofenceAction.TriggerAlarm(TriggerReason.ENTERED_ZONE), underground2.action)
    }

    @Test
    fun backupTimerFiresWhenExpiredUnderground() {
        val evaluator = GeofenceEvaluator(
            baseConfig(mode = TransportMode.TRAM_METRO).copy(backupTimerMs = 600_000L),
            startTimeMs = 0L
        )
        assertEquals(GeofenceAction.None, evaluator.checkBackupTimer(599_999L))
        assertEquals(1L, evaluator.remainingBackupTimerSeconds(599_500L))
        assertEquals(
            GeofenceAction.TriggerAlarm(TriggerReason.BACKUP_TIMER),
            evaluator.checkBackupTimer(600_000L)
        )
    }

    @Test
    fun closingSpeedEtaStaysStableAcrossShortStopAndClearsWhenMovingAway() {
        val evaluator = GeofenceEvaluator(baseConfig(radiusMeters = 500.0), startTimeMs = 0L)
        // Start ~3.33 km north (0.030 deg), move south at ~10 m/s over 30s
        evaluator.evaluate(LocationSample(targetLat + 0.030, targetLon, 15f, 10f, 0L))
        evaluator.evaluate(LocationSample(targetLat + 0.0285, targetLon, 15f, 10f, 15_000L))
        val moving = evaluator.evaluate(LocationSample(targetLat + 0.027, targetLon, 15f, 10f, 30_000L))
        assertTrue("Expected realistic ETA ~200-350s, got ${moving.etaSeconds}", moving.etaSeconds in 150L..360L)

        // Pause at red light for 20s (speed = 0): ETA should NOT explode to 3000s or null
        val stopped = evaluator.evaluate(LocationSample(targetLat + 0.027, targetLon, 15f, 0f, 50_000L))
        assertTrue("Expected stable ETA during 20s stop, got ${stopped.etaSeconds}", stopped.etaSeconds in 150L..420L)

        // Move steadily away from target -> ETA becomes null
        evaluator.evaluate(LocationSample(targetLat + 0.032, targetLon, 15f, 10f, 80_000L))
        val away = evaluator.evaluate(LocationSample(targetLat + 0.038, targetLon, 15f, 10f, 110_000L))
        assertEquals(null, away.etaSeconds)
    }
}
