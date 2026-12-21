package com.stopalert.app.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.stopalert.app.BuildConfig
import com.stopalert.app.data.network.ReleaseUpdate
import com.stopalert.app.data.prefs.AppLanguage
import com.stopalert.app.data.prefs.AppPreferences
import com.stopalert.app.data.prefs.AppThemeMode
import com.stopalert.app.data.prefs.UserSettings
import com.stopalert.app.ui.theme.LocalAppStrings
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: UserSettings,
    preferences: AppPreferences,
    availableUpdate: ReleaseUpdate?,
    updateCheckMessage: String?,
    isCheckingUpdate: Boolean,
    onCheckUpdates: () -> Unit,
    onOpenPermissions: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = LocalAppStrings.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.settingsTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = s.back)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val cardColors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                contentColor = MaterialTheme.colorScheme.onSurface
            )

            // Appearance (System / Light / Dark)
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s.appearanceTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = s.appearanceSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppThemeMode.entries.forEach { mode ->
                            val label = when (mode) {
                                AppThemeMode.SYSTEM -> s.themeSystem
                                AppThemeMode.LIGHT -> s.themeLight
                                AppThemeMode.DARK -> s.themeDark
                            }
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { preferences.setThemeMode(mode) } },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }

            // Language (System / Magyar / English)
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s.languageTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        text = s.languageSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppLanguage.entries.forEach { lang ->
                            val label = when (lang) {
                                AppLanguage.SYSTEM -> s.themeSystem
                                AppLanguage.HU -> "Magyar"
                                AppLanguage.EN -> "English"
                            }
                            FilterChip(
                                selected = settings.language == lang,
                                onClick = { scope.launch { preferences.setLanguage(lang) } },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }

            // Tracking & Geofence Safeguards
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(s.geofenceSafeguards, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                    SettingToggleRow(
                        title = s.dynamicSpeedTitle,
                        subtitle = s.dynamicSpeedSub,
                        checked = settings.dynamicSpeedRadiusEnabled,
                        onCheckedChange = { scope.launch { preferences.setDynamicSpeedRadiusEnabled(it) } }
                    )

                    SettingToggleRow(
                        title = s.autoCacheTitle,
                        subtitle = s.autoCacheSub,
                        checked = settings.autoCacheOfflineTiles,
                        onCheckedChange = { scope.launch { preferences.setAutoCacheOfflineTiles(it) } }
                    )

                    Column {
                        Text(
                            text = s.snoozeDuration(settings.snoozeDurationSeconds),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Slider(
                            value = settings.snoozeDurationSeconds.toFloat(),
                            onValueChange = { scope.launch { preferences.setSnoozeDurationSeconds(it.roundToInt()) } },
                            valueRange = 30f..300f,
                            steps = 8
                        )
                    }

                    Column {
                        Text(
                            text = s.backupInnerRadius(settings.backupInnerRadiusMeters),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Slider(
                            value = settings.backupInnerRadiusMeters.toFloat(),
                            onValueChange = { scope.launch { preferences.setBackupInnerRadiusMeters(it.roundToInt()) } },
                            valueRange = 100f..500f,
                            steps = 7
                        )
                    }

                    Column {
                        Text(
                            text = s.gpsDriftFilter(settings.maxAccuracyMeters.roundToInt()),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Slider(
                            value = settings.maxAccuracyMeters,
                            onValueChange = { scope.launch { preferences.setMaxAccuracyMeters(it) } },
                            valueRange = 30f..200f,
                            steps = 16
                        )
                    }
                }
            }

            // OEM Battery Killers & Permissions
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.BatteryAlert, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(s.oemBatteryTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = s.oemBatteryBody(Build.MANUFACTURER.replaceFirstChar { it.uppercase() }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onOpenPermissions) {
                            Text(s.reviewPermissions)
                        }
                        Button(onClick = {
                            val slug = Build.MANUFACTURER.lowercase().replace(" ", "")
                            val url = "https://dontkillmyapp.com/$slug"
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                            Spacer(modifier = Modifier.padding(horizontal = 3.dp))
                            Text("dontkillmyapp.com")
                        }
                    }
                }
            }

            // GitHub Releases Update Checker
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(s.updatesTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = s.installedVersion(BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (updateCheckMessage != null) {
                        Text(
                            text = updateCheckMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onCheckUpdates, enabled = !isCheckingUpdate) {
                            Text(if (isCheckingUpdate) s.checkingUpdates else s.checkForUpdates)
                        }
                        if (availableUpdate != null) {
                            Button(onClick = {
                                val url = availableUpdate.apkDownloadUrl ?: availableUpdate.htmlUrl
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }) {
                                Text(s.downloadTag(availableUpdate.tagName))
                            }
                        }
                    }
                }
            }

            // Local-Only Privacy
            Card(colors = cardColors) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Text(s.privacyTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = s.privacyBody,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
