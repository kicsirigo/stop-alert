package com.stopalert.app.ui.alarm

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stopalert.app.data.prefs.AppLanguage
import com.stopalert.app.data.prefs.AppPreferences
import com.stopalert.app.data.prefs.UserSettings
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.service.LocationTrackingService
import com.stopalert.app.service.TrackingState
import com.stopalert.app.service.TrackingStateHolder
import com.stopalert.app.ui.theme.EnglishStrings
import com.stopalert.app.ui.theme.HungarianStrings
import com.stopalert.app.ui.theme.LocalAppStrings
import com.stopalert.app.ui.theme.StopAlertTheme
import java.util.Locale

class AlarmRingingActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenBehavior()
        val preferences = AppPreferences(applicationContext)

        setContent {
            val settings by preferences.settingsFlow.collectAsStateWithLifecycle(initialValue = UserSettings())
            val systemIsHu = Locale.getDefault().language.equals("hu", ignoreCase = true)
            val strings = when (settings.language) {
                AppLanguage.HU -> HungarianStrings
                AppLanguage.EN -> EnglishStrings
                AppLanguage.SYSTEM -> if (systemIsHu) HungarianStrings else EnglishStrings
            }
            CompositionLocalProvider(LocalAppStrings provides strings) {
                StopAlertTheme(darkTheme = true) {
                    val state by TrackingStateHolder.state.collectAsStateWithLifecycle()

                    LaunchedEffect(state) {
                        if (state !is TrackingState.Ringing) {
                            finish()
                        }
                    }

                    val ringing = state as? TrackingState.Ringing
                    if (ringing != null) {
                        AlarmRingingContent(
                            destinationName = ringing.target.name,
                            distanceMeters = ringing.distanceMeters,
                            snoozeSeconds = ringing.target.snoozeDurationSeconds,
                            backupInnerRadiusMeters = ringing.target.backupInnerRadiusMeters,
                            isTestAlarm = ringing.isTestAlarm,
                            onStop = {
                                startService(LocationTrackingService.buildStopIntent(this))
                                finish()
                            },
                            onSnooze = {
                                startService(LocationTrackingService.buildSnoozeIntent(this))
                                finish()
                            }
                        )
                    }
                }
            }
        }
    }

    private fun configureLockScreenBehavior() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

@Composable
private fun AlarmRingingContent(
    destinationName: String,
    distanceMeters: Double?,
    snoozeSeconds: Int,
    backupInnerRadiusMeters: Int,
    isTestAlarm: Boolean,
    onStop: () -> Unit,
    onSnooze: () -> Unit
) {
    val s = LocalAppStrings.current
    val infiniteTransition = rememberInfiniteTransition(label = "alarm_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF14080A))
            .padding(28.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(124.dp)
                        .scale(pulseScale)
                        .background(Color(0xFFEF4444).copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .background(Color(0xFFEF4444), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.NotificationsActive,
                            contentDescription = null,
                            tint = Color(0xFFF1F5F9),
                            modifier = Modifier.size(44.dp)
                        )
                    }
                }

                Text(
                    text = if (isTestAlarm) s.testAlarmBanner else s.wakeUpBanner,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color(0xFFFCA5A5),
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = destinationName,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color(0xFFF1F5F9),
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center
                )

                if (distanceMeters != null) {
                    Text(
                        text = s.distanceFromDestination(GeoMath.formatDistance(distanceMeters)),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color(0xFFFDE68A)
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Button(
                    onClick = onStop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text(
                        text = s.stopAlarm,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFFF1F5F9)
                    )
                }

                if (!isTestAlarm) {
                    OutlinedButton(
                        onClick = onSnooze,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            text = s.snoozeButton(snoozeSeconds, backupInnerRadiusMeters),
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFF1F5F9)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}
