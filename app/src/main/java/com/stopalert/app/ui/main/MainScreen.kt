package com.stopalert.app.ui.main

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Train
import androidx.compose.material.icons.filled.Tram
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.domain.TransportMode
import com.stopalert.app.service.TrackingState
import com.stopalert.app.ui.favorites.FavoritesSheet
import com.stopalert.app.ui.map.MapLibreMapView
import com.stopalert.app.ui.onboarding.PermissionsSheet
import com.stopalert.app.ui.settings.SettingsScreen
import com.stopalert.app.ui.theme.LocalAppStrings
import kotlin.math.roundToInt

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    darkTheme: Boolean
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val trackingState by viewModel.trackingState.collectAsStateWithLifecycle()
    val savedZones by viewModel.savedZones.collectAsStateWithLifecycle()
    val userSettings by viewModel.userSettings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val s = LocalAppStrings.current

    LaunchedEffect(Unit) {
        viewModel.refreshAlarmVolumeWarning()
    }

    if (uiState.showSettingsScreen) {
        SettingsScreen(
            settings = userSettings,
            preferences = viewModel.preferences,
            availableUpdate = uiState.availableUpdate,
            updateCheckMessage = uiState.updateCheckMessage,
            isCheckingUpdate = uiState.isCheckingUpdate,
            onCheckUpdates = { viewModel.checkForUpdates(manual = true) },
            onOpenPermissions = {
                viewModel.setShowSettings(false)
                viewModel.setShowPermissions(true)
            },
            onBack = { viewModel.setShowSettings(false) }
        )
        return
    }

    val isArmed = trackingState !is TrackingState.Idle
    val armedState = trackingState as? TrackingState.Armed
    val activeUserLoc = armedState?.userLocation ?: uiState.userLocation
    // Keep the armed red circle strictly fixed to the user's chosen radius (no speed-jitter resizing)
    val activeRadius = armedState?.target?.radiusMeters ?: uiState.radiusMeters.toDouble()

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Full-screen MapLibre map
            MapLibreMapView(
                modifier = Modifier.fillMaxSize(),
                destination = armedState?.target?.let {
                    com.stopalert.app.domain.GeoPoint(it.latitude, it.longitude)
                } ?: uiState.selectedDestination,
                radiusMeters = activeRadius,
                backupInnerRadiusMeters = armedState?.backupInnerRadiusMeters,
                userLocation = activeUserLoc,
                transitStops = uiState.transitStops,
                transitLinesGeoJson = uiState.transitLinesGeoJson,
                hungaryMaskGeoJson = uiState.hungaryMaskGeoJson,
                showTransitStops = uiState.showTransitStops,
                isArmed = isArmed,
                darkTheme = darkTheme,
                cameraRequest = uiState.cameraRequest,
                onMapTap = viewModel::onMapTap,
                onTransitStopTap = viewModel::onSelectTransitStop,
                onMapViewportChanged = viewModel::onMapViewportChanged
            )

            // Fixed center crosshair when Drop Pin mode is active
            if (uiState.isPinMode && !isArmed) {
                Icon(
                    imageVector = Icons.Filled.LocationOn,
                    contentDescription = "Pin crosshair",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(bottom = 36.dp)
                        .size(44.dp)
                )
            }

            // Top Floating Search + Update Banner (hidden while Armed to maximize map area)
            if (!isArmed) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Search bar
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        shadowElevation = 6.dp,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        Column {
                            OutlinedTextField(
                                value = uiState.searchQuery,
                                onValueChange = viewModel::onSearchQueryChanged,
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text(s.searchPlaceholder) },
                                singleLine = true,
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search") },
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (uiState.isSearching) {
                                            CircularProgressIndicator(
                                                modifier = Modifier
                                                    .size(18.dp)
                                                    .padding(end = 4.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else if (uiState.searchQuery.isNotEmpty()) {
                                            IconButton(
                                                onClick = viewModel::clearSearch,
                                                modifier = Modifier.size(36.dp)
                                            ) {
                                                Icon(Icons.Filled.Close, contentDescription = "Clear")
                                            }
                                        }
                                        IconButton(
                                            onClick = { viewModel.setShowFavorites(true) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(Icons.Filled.Bookmarks, contentDescription = "Favorites & Recents")
                                        }
                                        IconButton(
                                            onClick = { viewModel.setShowSettings(true) },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(Icons.Filled.Settings, contentDescription = "Settings")
                                        }
                                    }
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    focusedLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unfocusedLeadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    focusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unfocusedTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                                    unfocusedBorderColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                                ),
                                shape = RoundedCornerShape(16.dp)
                            )

                            AnimatedVisibility(visible = uiState.searchResults.isNotEmpty()) {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 4.dp)
                                ) {
                                    items(uiState.searchResults) { place ->
                                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                        Surface(
                                            onClick = { viewModel.onSelectSearchPlace(place) },
                                            color = MaterialTheme.colorScheme.surface
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                            ) {
                                                Text(
                                                    text = place.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (place.subtitle.isNotBlank()) {
                                                    Text(
                                                        text = place.subtitle,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (uiState.searchError != null) {
                                Text(
                                    text = uiState.searchError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    // GitHub Update Banner
                    val update = uiState.availableUpdate
                    if (update != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = s.newReleaseAvailable(update.tagName),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    val url = update.apkDownloadUrl ?: update.htmlUrl
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                }) {
                                    Text(s.download)
                                }
                                IconButton(onClick = viewModel::dismissUpdateBanner, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Bottom-anchored thumb-zone container
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    if (uiState.isPinMode && !isArmed) {
                        Button(
                            onClick = viewModel::confirmCenterPin,
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Filled.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(s.setPinHere, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.End
                    ) {
                        if (!isArmed) {
                            SmallFloatingActionButton(
                                onClick = viewModel::toggleTransitStops,
                                containerColor = if (uiState.showTransitStops) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                contentColor = if (uiState.showTransitStops) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            ) {
                                if (uiState.isLoadingStops) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.DirectionsBus, contentDescription = "Toggle HU Transit Stops")
                                }
                            }

                            SmallFloatingActionButton(
                                onClick = viewModel::togglePinMode,
                                containerColor = if (uiState.isPinMode) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                contentColor = if (uiState.isPinMode) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            ) {
                                Icon(Icons.Filled.PushPin, contentDescription = "Drop Pin Mode")
                            }
                        }

                        SmallFloatingActionButton(
                            onClick = { viewModel.refreshLastKnownLocation(moveCamera = true) },
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ) {
                            Icon(Icons.Filled.MyLocation, contentDescription = "My Location")
                        }
                    }
                }

                // Bottom Control Panel (compact Trip Card when Armed; full setup panel when Idle)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    shadowElevation = 12.dp,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                    contentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    if (armedState != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Status pill + GPS accuracy
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ) {
                                    Text(
                                        text = if (armedState.isSnoozed) s.snoozedBackupActive else s.trackingArmed,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = armedState.accuracyMeters?.let { "GPS ±${it.roundToInt()} m" } ?: s.locating,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // Destination + Live Distance / ETA
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = armedState.target.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(GeoMath.formatDistance(armedState.target.radiusMeters))
                                            if (armedState.target.vibrationOnly) {
                                                append(" • ")
                                                append(s.vibrateOnlyShort)
                                            }
                                            if (armedState.backupTimerRemainingSeconds != null) {
                                                val rem = armedState.backupTimerRemainingSeconds
                                                val formattedTimer = String.format(
                                                    java.util.Locale.US,
                                                    "%d:%02d",
                                                    rem / 60L,
                                                    rem % 60L
                                                )
                                                append(" • ")
                                                append(formattedTimer)
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = armedState.distanceMeters?.let { GeoMath.formatDistance(it) } ?: s.waitingForFix,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "ETA ${GeoMath.formatEta(armedState.etaSeconds)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (armedState.gpsStaleWarning || armedState.lowBatteryWarning) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = buildString {
                                            if (armedState.gpsStaleWarning) append(s.gpsSignalLostWarning)
                                            if (armedState.lowBatteryWarning) append(s.lowBatteryWarning)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }

                            Button(
                                onClick = viewModel::disarmAlarm,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(Icons.Filled.NotificationsOff, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(s.stopTracking, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Destination header + Favorite star
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val destTitle = when {
                            uiState.selectedDestination == null -> s.tapOrSearchDestination
                            uiState.destinationName == "Pinned Destination" -> s.pinnedDestination
                            else -> uiState.destinationName
                        }
                        Text(
                            text = destTitle,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (uiState.destinationSubtitle.isNotBlank()) {
                            Text(
                                text = uiState.destinationSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (uiState.selectedDestination != null && !isArmed) {
                        IconButton(onClick = { viewModel.setShowRenamePinDialog(true) }) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Rename destination",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = viewModel::toggleCurrentDestinationFavorite) {
                            Icon(
                                imageVector = if (uiState.isCurrentDestinationFavorite) {
                                    Icons.Filled.Star
                                } else {
                                    Icons.Outlined.StarOutline
                                },
                                contentDescription = "Favorite",
                                tint = if (uiState.isCurrentDestinationFavorite) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }

                // Line numbers & directions for selected transit stop
                if (uiState.selectedStopRoutes.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(uiState.selectedStopRoutes) { route ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ) {
                                        Text(
                                            text = route.line,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                    if (route.destination.isNotBlank()) {
                                        Text(
                                            text = "→ ${route.destination}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Transport Mode Preset Chips (all 5 visible without clipping)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TransportMode.entries.forEach { mode ->
                        val selected = uiState.selectedTransportMode == mode
                        Surface(
                            onClick = { if (!isArmed) viewModel.onSelectTransportMode(mode) },
                            enabled = !isArmed,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            contentColor = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = when (mode) {
                                        TransportMode.CAR -> Icons.Filled.DirectionsCar
                                        TransportMode.TRAIN -> Icons.Filled.Train
                                        TransportMode.BUS -> Icons.Filled.DirectionsBus
                                        TransportMode.TRAM_METRO -> Icons.Filled.Tram
                                        TransportMode.BIKE_WALK -> Icons.AutoMirrored.Filled.DirectionsWalk
                                    },
                                    contentDescription = mode.shortLabel,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = when (mode) {
                                        TransportMode.CAR -> s.modeCar
                                        TransportMode.TRAIN -> s.modeTrain
                                        TransportMode.BUS -> s.modeBus
                                        TransportMode.TRAM_METRO -> s.modeTram
                                        TransportMode.BIKE_WALK -> s.modeWalk
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Clip
                                )
                            }
                        }
                    }
                }

                // Radius Slider
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = s.alertRadius,
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            text = GeoMath.formatDistance(uiState.radiusMeters.toDouble()),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = uiState.radiusMeters.toFloat(),
                        onValueChange = { viewModel.onRadiusChanged(it.roundToInt()) },
                        enabled = !isArmed,
                        valueRange = 150f..5000f
                    )
                }

                // Tunnel backup timer row (shown in Tram/Metro mode when not armed)
                if (uiState.selectedTransportMode == TransportMode.TRAM_METRO && !isArmed) {
                    val autoMin = viewModel.suggestedMetroBackupMinutes(uiState)
                    val presetOptions = buildList<Pair<Int?, String>> {
                        add(null to s.timerOff)
                        if (autoMin != null) add(autoMin to s.timerAuto(autoMin))
                        for (m in listOf(5, 10, 15, 20)) {
                            if (m != autoMin) add(m to s.timerMinutes(m))
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = s.tunnelBackupTimer,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(presetOptions) { (minutes, label) ->
                                val selected = uiState.backupTimerMinutes == minutes
                                Surface(
                                    onClick = { viewModel.onSelectBackupTimerMinutes(minutes) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    },
                                    contentColor = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Vibration-only switch + Alarm Volume == 0 Warning
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = s.vibrationOnly,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = uiState.vibrationOnly,
                        enabled = !isArmed,
                        onCheckedChange = viewModel::onToggleVibrationOnly
                    )
                }

                if (uiState.isAlarmVolumeZero && !uiState.vibrationOnly) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = s.alarmVolumeZeroWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
                            }) {
                                Text(s.soundButton)
                            }
                        }
                    }
                }

                // Primary CTA Row: Arm/Disarm + Test Alarm
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = viewModel::triggerTestAlarm,
                        modifier = Modifier.height(50.dp)
                    ) {
                        Text(s.testButton)
                    }

                    if (isArmed) {
                        Button(
                            onClick = viewModel::disarmAlarm,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Filled.NotificationsOff, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(s.stopTracking, fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = viewModel::armAlarm,
                            enabled = uiState.selectedDestination != null,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp)
                        ) {
                            Icon(Icons.Filled.NotificationsActive, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(s.armAlarm, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            }
        }
        }
    }
    }

    if (uiState.showFavoritesSheet) {
        FavoritesSheet(
            zones = savedZones,
            onDismiss = { viewModel.setShowFavorites(false) },
            onSelect = { viewModel.selectSavedZone(it, armImmediately = false) },
            onArmNow = { viewModel.selectSavedZone(it, armImmediately = true) },
            onToggleFavorite = viewModel::toggleZoneFavorite,
            onDelete = viewModel::deleteSavedZone
        )
    }

    if (uiState.showPermissionsSheet) {
        PermissionsSheet(
            onDismiss = { viewModel.setShowPermissions(false) },
            onLocationGranted = { viewModel.refreshLastKnownLocation(moveCamera = true) }
        )
    }

    if (uiState.showRenamePinDialog) {
        var nameInput by remember(uiState.destinationName) { mutableStateOf(uiState.destinationName) }
        AlertDialog(
            onDismissRequest = { viewModel.setShowRenamePinDialog(false) },
            title = { Text(s.renamePinTitle) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    singleLine = true,
                    placeholder = { Text(s.renamePinPlaceholder) }
                )
            },
            confirmButton = {
                Button(onClick = { viewModel.renameDestination(nameInput) }) {
                    Text(s.save)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.setShowRenamePinDialog(false) }) {
                    Text(s.cancel)
                }
            }
        )
    }
}
