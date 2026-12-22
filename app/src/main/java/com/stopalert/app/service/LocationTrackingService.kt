package com.stopalert.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.stopalert.app.MainActivity
import com.stopalert.app.R
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.domain.GeoPoint
import com.stopalert.app.domain.GeofenceAction
import com.stopalert.app.domain.GeofenceConfig
import com.stopalert.app.domain.GeofenceEvaluator
import com.stopalert.app.domain.LocationSample
import com.stopalert.app.domain.TransportMode
import com.stopalert.app.domain.TriggerReason
import com.stopalert.app.ui.alarm.AlarmRingingActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LocationTrackingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var alarmPlayer: AlarmPlayer

    private var activeTarget: ActiveTarget? = null
    private var evaluator: GeofenceEvaluator? = null
    private var currentIntervalMs: Long = 5_000L
    private var latestBatteryPercent: Int? = null
    private var lastSafetyWarningKey: String? = null
    private var isTestAlarmActive: Boolean = false

    private var watchdogJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val locationListener = LocationListener { location ->
        handleLocationUpdate(location)
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                latestBatteryPercent = (level * 100) / scale
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        alarmPlayer = AlarmPlayer(this)
        createNotificationChannels()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val target = extractTarget(intent)
                if (target != null) {
                    startTracking(target)
                } else {
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopTrackingAndExit()
            }
            ACTION_SNOOZE -> {
                handleSnooze()
            }
            ACTION_TEST_ALARM -> {
                val vibrationOnly = intent.getBooleanExtra(EXTRA_VIBRATION_ONLY, false)
                startTestAlarm(vibrationOnly)
            }
            else -> {
                if (activeTarget == null && !isTestAlarmActive) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        watchdogJob?.cancel()
        stopLocationUpdates()
        alarmPlayer.stop()
        releaseWakeLock()
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        notificationManager.cancel(NOTIFICATION_ID_ALARM)
        notificationManager.cancel(NOTIFICATION_ID_SAFETY)
        TrackingStateHolder.update(TrackingState.Idle)
        serviceScope.cancel()
    }

    private fun startTracking(target: ActiveTarget) {
        isTestAlarmActive = false
        alarmPlayer.stop()
        notificationManager.cancel(NOTIFICATION_ID_ALARM)
        notificationManager.cancel(NOTIFICATION_ID_SAFETY)
        lastSafetyWarningKey = null

        activeTarget = target
        val config = GeofenceConfig(
            targetLat = target.latitude,
            targetLon = target.longitude,
            radiusMeters = target.radiusMeters,
            transportMode = target.transportMode,
            dynamicSpeedRadiusEnabled = target.dynamicSpeedRadiusEnabled,
            maxAccuracyMeters = target.maxAccuracyMeters,
            snoozeDurationMs = target.snoozeDurationSeconds * 1000L,
            backupInnerRadiusMeters = target.backupInnerRadiusMeters.toDouble(),
            backupTimerMs = target.backupTimerMinutes?.takeIf { it > 0 }?.let { it * 60_000L }
        )
        val nowMs = System.currentTimeMillis()
        evaluator = GeofenceEvaluator(config = config, startTimeMs = nowMs)

        val initialState = TrackingState.Armed(
            target = target,
            effectiveRadiusMeters = target.radiusMeters,
            backupTimerRemainingSeconds = evaluator?.remainingBackupTimerSeconds(nowMs)
        )
        TrackingStateHolder.update(initialState)

        val notification = buildTrackingNotification(
            targetName = target.name,
            distanceText = "Acquiring GPS…",
            etaText = "—"
        )
        if (!startForegroundCompat(notification)) {
            stopTrackingAndExit()
            return
        }

        currentIntervalMs = 3_000L
        startLocationUpdates(currentIntervalMs)
        startWatchdogLoop()
    }

    private fun startTestAlarm(vibrationOnly: Boolean) {
        isTestAlarmActive = true
        val testTarget = activeTarget ?: ActiveTarget(
            name = "Test Alarm",
            latitude = 0.0,
            longitude = 0.0,
            radiusMeters = 500.0,
            transportMode = TransportMode.BUS,
            vibrationOnly = vibrationOnly,
            dynamicSpeedRadiusEnabled = false,
            snoozeDurationSeconds = 60,
            backupInnerRadiusMeters = 200,
            maxAccuracyMeters = 100f
        )

        triggerAlarm(
            target = testTarget.copy(vibrationOnly = vibrationOnly),
            distanceMeters = null,
            reason = null,
            isTest = true
        )
    }

    private fun handleSnooze() {
        if (isTestAlarmActive) {
            stopTrackingAndExit()
            return
        }
        val target = activeTarget ?: return
        val eval = evaluator ?: return

        alarmPlayer.stop()
        releaseWakeLock()
        notificationManager.cancel(NOTIFICATION_ID_ALARM)

        eval.onSnooze(System.currentTimeMillis())

        val prev = TrackingStateHolder.state.value
        val lastDist = when (prev) {
            is TrackingState.Armed -> prev.distanceMeters
            is TrackingState.Ringing -> prev.distanceMeters
            TrackingState.Idle -> null
        }

        TrackingStateHolder.update(
            TrackingState.Armed(
                target = target,
                distanceMeters = lastDist,
                effectiveRadiusMeters = target.radiusMeters,
                isSnoozed = true,
                backupInnerRadiusMeters = eval.backupInnerRadius
            )
        )

        val notif = buildTrackingNotification(
            targetName = "${target.name} (Snoozed)",
            distanceText = lastDist?.let { GeoMath.formatDistance(it) } ?: "Snoozed",
            etaText = "Backup ${target.snoozeDurationSeconds}s / ${eval.backupInnerRadius.toInt()}m"
        )
        notificationManager.notify(NOTIFICATION_ID_TRACKING, notif)
    }

    private fun stopTrackingAndExit() {
        isTestAlarmActive = false
        activeTarget = null
        evaluator = null
        watchdogJob?.cancel()
        stopLocationUpdates()
        alarmPlayer.stop()
        releaseWakeLock()
        notificationManager.cancel(NOTIFICATION_ID_ALARM)
        notificationManager.cancel(NOTIFICATION_ID_SAFETY)
        TrackingStateHolder.update(TrackingState.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun handleLocationUpdate(location: Location) {
        val target = activeTarget ?: return
        val eval = evaluator ?: return

        val sample = LocationSample(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else 999f,
            speedMps = if (location.hasSpeed()) location.speed else null,
            timestampMs = System.currentTimeMillis()
        )

        val result = eval.evaluate(sample)

        if (result.accepted) {
            // Adaptively adjust polling cadence if tier changed meaningfully
            if (kotlin.math.abs(result.recommendedIntervalMs - currentIntervalMs) >= 1_500L) {
                currentIntervalMs = result.recommendedIntervalMs
                startLocationUpdates(currentIntervalMs)
            }

            val currentState = TrackingStateHolder.state.value
            val isSnoozed = (currentState as? TrackingState.Armed)?.isSnoozed == true
            val safety = eval.evaluateSafetyNet(System.currentTimeMillis(), latestBatteryPercent)

            if (currentState !is TrackingState.Ringing) {
                TrackingStateHolder.update(
                    TrackingState.Armed(
                        target = target,
                        userLocation = GeoPoint(location.latitude, location.longitude),
                        distanceMeters = result.distanceMeters,
                        effectiveRadiusMeters = result.effectiveRadiusMeters,
                        etaSeconds = result.etaSeconds,
                        accuracyMeters = sample.accuracyMeters,
                        isSnoozed = isSnoozed,
                        backupInnerRadiusMeters = if (isSnoozed) eval.backupInnerRadius else null,
                        backupTimerRemainingSeconds = eval.remainingBackupTimerSeconds(System.currentTimeMillis()),
                        gpsStaleWarning = safety.gpsStale,
                        lowBatteryWarning = safety.lowBattery
                    )
                )

                val distText = result.distanceMeters?.let { GeoMath.formatDistance(it) } ?: "—"
                val etaText = GeoMath.formatEta(result.etaSeconds)
                val title = if (isSnoozed) "${target.name} (Snoozed)" else target.name
                notificationManager.notify(
                    NOTIFICATION_ID_TRACKING,
                    buildTrackingNotification(title, distText, etaText)
                )
            }

            if (result.action is GeofenceAction.TriggerAlarm) {
                triggerAlarm(
                    target = target,
                    distanceMeters = result.distanceMeters,
                    reason = result.action.reason,
                    isTest = false
                )
            }
        }
    }

    private fun startWatchdogLoop() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(15_000L)
                val target = activeTarget ?: continue
                val eval = evaluator ?: continue
                val now = System.currentTimeMillis()

                val snoozeAction = eval.checkSnoozeTimeout(now)
                if (snoozeAction is GeofenceAction.TriggerAlarm) {
                    val lastDist = (TrackingStateHolder.state.value as? TrackingState.Armed)?.distanceMeters
                    triggerAlarm(target, lastDist, snoozeAction.reason, isTest = false)
                    continue
                }

                val backupTimerAction = eval.checkBackupTimer(now)
                if (backupTimerAction is GeofenceAction.TriggerAlarm) {
                    val lastDist = (TrackingStateHolder.state.value as? TrackingState.Armed)?.distanceMeters
                    triggerAlarm(target, lastDist, backupTimerAction.reason, isTest = false)
                    continue
                }

                val safety = eval.evaluateSafetyNet(now, latestBatteryPercent)
                val current = TrackingStateHolder.state.value
                if (current is TrackingState.Armed) {
                    TrackingStateHolder.update(
                        current.copy(
                            backupTimerRemainingSeconds = eval.remainingBackupTimerSeconds(now),
                            gpsStaleWarning = safety.gpsStale,
                            lowBatteryWarning = safety.lowBattery
                        )
                    )
                }

                if (safety.gpsStale || safety.lowBattery) {
                    val warningKey = "${safety.gpsStale}_${safety.lowBattery}"
                    if (warningKey != lastSafetyWarningKey) {
                        lastSafetyWarningKey = warningKey
                        postSafetyNetNotification(safety.gpsStale, safety.lowBattery)
                    }
                } else if (lastSafetyWarningKey != null) {
                    lastSafetyWarningKey = null
                    notificationManager.cancel(NOTIFICATION_ID_SAFETY)
                }
            }
        }
    }

    private fun triggerAlarm(
        target: ActiveTarget,
        distanceMeters: Double?,
        reason: TriggerReason?,
        isTest: Boolean
    ) {
        acquireWakeLock()
        TrackingStateHolder.update(
            TrackingState.Ringing(
                target = target,
                distanceMeters = distanceMeters,
                reason = reason,
                isTestAlarm = isTest
            )
        )

        alarmPlayer.start(vibrationOnly = target.vibrationOnly)

        val fullScreenIntent = Intent(this, AlarmRingingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            101,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, LocationTrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, LocationTrackingService::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = when {
            isTest -> "Test alarm active — tap Stop to silence"
            distanceMeters != null -> "Arriving at ${target.name} (${GeoMath.formatDistance(distanceMeters)} away)"
            else -> "Entering zone: ${target.name}"
        }

        val alarmNotifBuilder = NotificationCompat.Builder(this, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(if (isTest) "Stop Alert — Test Alarm" else "Wake up! Approaching ${target.name}")
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addAction(0, "Stop", stopIntent)

        if (!isTest) {
            alarmNotifBuilder.addAction(0, "Snooze", snoozeIntent)
        }

        try {
            notificationManager.notify(NOTIFICATION_ID_ALARM, alarmNotifBuilder.build())
        } catch (e: Exception) {
            Log.w(TAG, "Unable to post alarm notification", e)
        }

        // Also start directly when app is in foreground / permitted
        try {
            startActivity(fullScreenIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Direct activity launch deferred to full-screen intent", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(intervalMs: Long) {
        if (!hasLocationPermission()) {
            Log.w(TAG, "Missing location permission; cannot start LocationManager updates")
            return
        }
        stopLocationUpdates()

        try {
            val providers = selectProviders()
            for (provider in providers) {
                locationManager.requestLocationUpdates(
                    provider,
                    intervalMs,
                    0f,
                    locationListener,
                    Looper.getMainLooper()
                )
            }
            // Seed with freshest last-known fix if recent (< 60s)
            val bestLast = providers.mapNotNull { runCatching { locationManager.getLastKnownLocation(it) }.getOrNull() }
                .filter { System.currentTimeMillis() - it.time <= 60_000L }
                .minByOrNull { it.accuracy }
            if (bestLast != null) {
                handleLocationUpdate(bestLast)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error requesting location updates", e)
        }
    }

    private fun selectProviders(): List<String> {
        val result = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)
        ) {
            result.add(LocationManager.FUSED_PROVIDER)
        }
        if (locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)) {
            result.add(LocationManager.GPS_PROVIDER)
        }
        // Always include NETWORK_PROVIDER so underground metro station 4G/Wi-Fi repeaters work
        if (locationManager.allProviders.contains(LocationManager.NETWORK_PROVIDER)) {
            result.add(LocationManager.NETWORK_PROVIDER)
        }
        return result
    }

    private fun stopLocationUpdates() {
        try {
            locationManager.removeUpdates(locationListener)
        } catch (_: Exception) {
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!hasLocationPermission()) {
                Log.w(TAG, "Cannot start location foreground service without location permission")
                return false
            }
            return try {
                startForeground(
                    NOTIFICATION_ID_TRACKING,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
                true
            } catch (e: SecurityException) {
                Log.e(TAG, "SecurityException starting location foreground service", e)
                false
            }
        } else {
            startForeground(NOTIFICATION_ID_TRACKING, notification)
            return true
        }
    }

    private fun buildTrackingNotification(
        targetName: String,
        distanceText: String,
        etaText: String
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            104,
            Intent(this, LocationTrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Armed: $targetName")
            .setContentText("Distance: $distanceText • ETA: $etaText")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun postSafetyNetNotification(gpsStale: Boolean, lowBattery: Boolean) {
        val message = when {
            gpsStale && lowBattery -> "Battery is low (${latestBatteryPercent}%) and no valid GPS fix has been received for over 3 minutes."
            gpsStale -> "No valid GPS fix for over 3 minutes (tunnel or weak signal). Alarm may be delayed."
            else -> "Battery is low (${latestBatteryPercent}%). Plug in to ensure your Stop Alert fires."
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_SAFETY)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle("Stop Alert Safety Warning")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID_SAFETY, notif)
    }

    private fun createNotificationChannels() {
        val trackingChannel = NotificationChannel(
            CHANNEL_TRACKING,
            "Active Trip Tracking",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent notification while Stop Alert is monitoring your location."
            setShowBadge(false)
        }

        val alarmChannel = NotificationChannel(
            CHANNEL_ALARM,
            "Destination Alarm",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Full-screen arrival alarm when entering your destination zone."
            setSound(null, null) // AlarmPlayer handles USAGE_ALARM audio directly
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setBypassDnd(true)
        }

        val safetyChannel = NotificationChannel(
            CHANNEL_SAFETY,
            "GPS & Battery Safety Warnings",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts if GPS signal is lost or battery drops critically low."
        }

        notificationManager.createNotificationChannel(trackingChannel)
        notificationManager.createNotificationChannel(alarmChannel)
        notificationManager.createNotificationChannel(safetyChannel)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "StopAlert::AlarmWakeLock"
        ).apply {
            acquire(5 * 60 * 1000L) // 5 min safety cap
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
    }

    private fun extractTarget(intent: Intent): ActiveTarget? {
        val lat = intent.getDoubleExtra(EXTRA_LAT, Double.NaN)
        val lon = intent.getDoubleExtra(EXTRA_LON, Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val backupMin = intent.getIntExtra(EXTRA_BACKUP_TIMER_MINUTES, 0).takeIf { it > 0 }
        return ActiveTarget(
            name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "Destination" },
            latitude = lat,
            longitude = lon,
            radiusMeters = intent.getDoubleExtra(EXTRA_RADIUS, 1000.0),
            transportMode = TransportMode.fromNameOrDefault(intent.getStringExtra(EXTRA_TRANSPORT_MODE)),
            vibrationOnly = intent.getBooleanExtra(EXTRA_VIBRATION_ONLY, false),
            dynamicSpeedRadiusEnabled = intent.getBooleanExtra(EXTRA_DYNAMIC_SPEED, false),
            snoozeDurationSeconds = intent.getIntExtra(EXTRA_SNOOZE_SECONDS, 60),
            backupInnerRadiusMeters = intent.getIntExtra(EXTRA_BACKUP_RADIUS, 200),
            maxAccuracyMeters = intent.getFloatExtra(EXTRA_MAX_ACCURACY, 100f),
            backupTimerMinutes = backupMin
        )
    }

    companion object {
        private const val TAG = "LocationTrackingService"

        const val ACTION_START = "com.stopalert.app.action.START"
        const val ACTION_STOP = "com.stopalert.app.action.STOP"
        const val ACTION_SNOOZE = "com.stopalert.app.action.SNOOZE"
        const val ACTION_TEST_ALARM = "com.stopalert.app.action.TEST_ALARM"

        const val EXTRA_NAME = "extra_name"
        const val EXTRA_LAT = "extra_lat"
        const val EXTRA_LON = "extra_lon"
        const val EXTRA_RADIUS = "extra_radius"
        const val EXTRA_TRANSPORT_MODE = "extra_transport_mode"
        const val EXTRA_VIBRATION_ONLY = "extra_vibration_only"
        const val EXTRA_DYNAMIC_SPEED = "extra_dynamic_speed"
        const val EXTRA_SNOOZE_SECONDS = "extra_snooze_seconds"
        const val EXTRA_BACKUP_RADIUS = "extra_backup_radius"
        const val EXTRA_MAX_ACCURACY = "extra_max_accuracy"
        const val EXTRA_BACKUP_TIMER_MINUTES = "extra_backup_timer_minutes"

        private const val CHANNEL_TRACKING = "stop_alert_tracking"
        private const val CHANNEL_ALARM = "stop_alert_alarm"
        private const val CHANNEL_SAFETY = "stop_alert_safety"

        private const val NOTIFICATION_ID_TRACKING = 1001
        private const val NOTIFICATION_ID_ALARM = 1002
        private const val NOTIFICATION_ID_SAFETY = 1003

        fun buildStartIntent(context: Context, target: ActiveTarget): Intent {
            return Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_NAME, target.name)
                putExtra(EXTRA_LAT, target.latitude)
                putExtra(EXTRA_LON, target.longitude)
                putExtra(EXTRA_RADIUS, target.radiusMeters)
                putExtra(EXTRA_TRANSPORT_MODE, target.transportMode.name)
                putExtra(EXTRA_VIBRATION_ONLY, target.vibrationOnly)
                putExtra(EXTRA_DYNAMIC_SPEED, target.dynamicSpeedRadiusEnabled)
                putExtra(EXTRA_SNOOZE_SECONDS, target.snoozeDurationSeconds)
                putExtra(EXTRA_BACKUP_RADIUS, target.backupInnerRadiusMeters)
                putExtra(EXTRA_MAX_ACCURACY, target.maxAccuracyMeters)
                putExtra(EXTRA_BACKUP_TIMER_MINUTES, target.backupTimerMinutes ?: 0)
            }
        }

        fun buildStopIntent(context: Context): Intent =
            Intent(context, LocationTrackingService::class.java).setAction(ACTION_STOP)

        fun buildSnoozeIntent(context: Context): Intent =
            Intent(context, LocationTrackingService::class.java).setAction(ACTION_SNOOZE)

        fun buildTestAlarmIntent(context: Context, vibrationOnly: Boolean): Intent =
            Intent(context, LocationTrackingService::class.java).apply {
                action = ACTION_TEST_ALARM
                putExtra(EXTRA_VIBRATION_ONLY, vibrationOnly)
            }
    }
}
