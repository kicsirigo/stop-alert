package com.stopalert.app.ui.main

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stopalert.app.BuildConfig
import com.stopalert.app.data.local.SavedZoneEntity
import com.stopalert.app.data.local.StopAlertDatabase
import com.stopalert.app.data.network.GitHubUpdateChecker
import com.stopalert.app.data.network.PhotonGeocoder
import com.stopalert.app.data.network.ReleaseUpdate
import com.stopalert.app.data.network.SearchPlace
import com.stopalert.app.data.prefs.AppPreferences
import com.stopalert.app.data.prefs.AppThemeMode
import com.stopalert.app.data.prefs.UserSettings
import com.stopalert.app.domain.GeoPoint
import com.stopalert.app.domain.TransportMode
import com.stopalert.app.service.ActiveTarget
import com.stopalert.app.service.AlarmPlayer
import com.stopalert.app.service.LocationTrackingService
import com.stopalert.app.service.TrackingState
import com.stopalert.app.service.TrackingStateHolder
import com.stopalert.app.ui.map.CameraMoveRequest
import com.stopalert.app.ui.map.OPENFREEMAP_DARK_STYLE
import com.stopalert.app.ui.map.OPENFREEMAP_LIBERTY_STYLE
import com.stopalert.app.ui.map.OfflineRegionManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val selectedDestination: GeoPoint? = null,
    val destinationName: String = "Tap map or search destination",
    val destinationSubtitle: String = "",
    val selectedTransportMode: TransportMode = TransportMode.BUS,
    val radiusMeters: Int = TransportMode.BUS.defaultRadiusMeters,
    val vibrationOnly: Boolean = false,
    val isCurrentDestinationFavorite: Boolean = false,
    val userLocation: GeoPoint? = null,
    val mapCenter: GeoPoint? = null,
    val cameraRequest: CameraMoveRequest? = null,
    val searchQuery: String = "",
    val searchResults: List<SearchPlace> = emptyList(),
    val isSearching: Boolean = false,
    val searchError: String? = null,
    val isAlarmVolumeZero: Boolean = false,
    val availableUpdate: ReleaseUpdate? = null,
    val updateCheckMessage: String? = null,
    val isCheckingUpdate: Boolean = false,
    val showFavoritesSheet: Boolean = false,
    val showSettingsScreen: Boolean = false,
    val showPermissionsSheet: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val database = StopAlertDatabase.getInstance(appContext)
    private val savedZoneDao = database.savedZoneDao()
    val preferences = AppPreferences(appContext)
    private val geocoder = PhotonGeocoder()
    private val offlineRegionManager = OfflineRegionManager(appContext)
    private val updateChecker = GitHubUpdateChecker(
        owner = BuildConfig.GITHUB_OWNER,
        repo = BuildConfig.GITHUB_REPO,
        currentVersionName = BuildConfig.VERSION_NAME
    )

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    val trackingState: StateFlow<TrackingState> = TrackingStateHolder.state

    val savedZones: StateFlow<List<SavedZoneEntity>> = savedZoneDao.observeAllZones()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val userSettings: StateFlow<UserSettings> = preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    private var searchJob: Job? = null

    init {
        refreshAlarmVolumeWarning()
        refreshLastKnownLocation(moveCamera = true)

        viewModelScope.launch {
            preferences.settingsFlow.collect { settings ->
                _uiState.update { state ->
                    state.copy(
                        vibrationOnly = if (trackingState.value is TrackingState.Idle) {
                            settings.vibrationOnlyDefault
                        } else {
                            state.vibrationOnly
                        },
                        showPermissionsSheet = if (!settings.onboardingCompleted) true else state.showPermissionsSheet
                    )
                }
            }
        }

        checkForUpdates(manual = false)
    }

    fun refreshAlarmVolumeWarning() {
        _uiState.update {
            it.copy(isAlarmVolumeZero = AlarmPlayer.isAlarmVolumeZero(appContext))
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshLastKnownLocation(moveCamera: Boolean) {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return

        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val best = lm.allProviders
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

        if (best != null) {
            val point = GeoPoint(best.latitude, best.longitude)
            _uiState.update { state ->
                state.copy(
                    userLocation = point,
                    cameraRequest = if (moveCamera) CameraMoveRequest(point, zoom = 13.5) else state.cameraRequest
                )
            }
        }
    }

    fun onMapTap(point: GeoPoint) {
        if (trackingState.value !is TrackingState.Idle) return
        val formatted = String.format("%.4f, %.4f", point.latitude, point.longitude)
        _uiState.update {
            it.copy(
                selectedDestination = point,
                destinationName = "Pinned Destination",
                destinationSubtitle = formatted,
                searchResults = emptyList()
            )
        }
        checkIfFavorite(point)
    }

    fun onMapCenterChanged(center: GeoPoint) {
        _uiState.update { it.copy(mapCenter = center) }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query, searchError = null) }
        searchJob?.cancel()
        if (query.trim().length < 2) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(350L)
            _uiState.update { it.copy(isSearching = true) }
            val bias = _uiState.value.userLocation ?: _uiState.value.mapCenter
            val result = geocoder.search(query, biasLat = bias?.latitude, biasLon = bias?.longitude)
            result.onSuccess { places ->
                _uiState.update {
                    it.copy(searchResults = places, isSearching = false, searchError = null)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        searchResults = emptyList(),
                        isSearching = false,
                        searchError = err.message ?: "Search unavailable offline"
                    )
                }
            }
        }
    }

    fun onSelectSearchPlace(place: SearchPlace) {
        val point = GeoPoint(place.latitude, place.longitude)
        _uiState.update {
            it.copy(
                selectedDestination = point,
                destinationName = place.name,
                destinationSubtitle = place.subtitle,
                searchQuery = place.name,
                searchResults = emptyList(),
                cameraRequest = CameraMoveRequest(point, zoom = 14.0)
            )
        }
        checkIfFavorite(point)
    }

    fun clearSearch() {
        _uiState.update { it.copy(searchQuery = "", searchResults = emptyList(), searchError = null) }
    }

    fun onSelectTransportMode(mode: TransportMode) {
        _uiState.update {
            it.copy(
                selectedTransportMode = mode,
                radiusMeters = mode.defaultRadiusMeters
            )
        }
    }

    fun onRadiusChanged(meters: Int) {
        _uiState.update { it.copy(radiusMeters = meters.coerceIn(150, 5000)) }
    }

    fun onToggleVibrationOnly(enabled: Boolean) {
        _uiState.update { it.copy(vibrationOnly = enabled) }
        viewModelScope.launch { preferences.setVibrationOnlyDefault(enabled) }
    }

    fun toggleCurrentDestinationFavorite() {
        val state = _uiState.value
        val dest = state.selectedDestination ?: return
        viewModelScope.launch {
            val existing = savedZoneDao.findNear(dest.latitude, dest.longitude)
            if (existing != null) {
                val nextFav = !existing.isFavorite
                savedZoneDao.update(
                    existing.copy(
                        name = state.destinationName,
                        subtitle = state.destinationSubtitle,
                        radiusMeters = state.radiusMeters,
                        transportModeName = state.selectedTransportMode.name,
                        vibrationOnly = state.vibrationOnly,
                        isFavorite = nextFav,
                        lastUsedAt = System.currentTimeMillis()
                    )
                )
                _uiState.update { it.copy(isCurrentDestinationFavorite = nextFav) }
            } else {
                savedZoneDao.insert(
                    SavedZoneEntity(
                        name = state.destinationName,
                        subtitle = state.destinationSubtitle,
                        latitude = dest.latitude,
                        longitude = dest.longitude,
                        radiusMeters = state.radiusMeters,
                        transportModeName = state.selectedTransportMode.name,
                        vibrationOnly = state.vibrationOnly,
                        isFavorite = true
                    )
                )
                _uiState.update { it.copy(isCurrentDestinationFavorite = true) }
            }
        }
    }

    fun selectSavedZone(zone: SavedZoneEntity, armImmediately: Boolean) {
        val point = GeoPoint(zone.latitude, zone.longitude)
        val mode = TransportMode.fromNameOrDefault(zone.transportModeName)
        _uiState.update {
            it.copy(
                selectedDestination = point,
                destinationName = zone.name,
                destinationSubtitle = zone.subtitle,
                selectedTransportMode = mode,
                radiusMeters = zone.radiusMeters,
                vibrationOnly = zone.vibrationOnly,
                isCurrentDestinationFavorite = zone.isFavorite,
                showFavoritesSheet = false,
                cameraRequest = CameraMoveRequest(point, zoom = 14.0)
            )
        }
        viewModelScope.launch { savedZoneDao.touchLastUsed(zone.id) }
        if (armImmediately) {
            armAlarm()
        }
    }

    fun toggleZoneFavorite(zone: SavedZoneEntity) {
        viewModelScope.launch { savedZoneDao.setFavorite(zone.id, !zone.isFavorite) }
    }

    fun deleteSavedZone(zone: SavedZoneEntity) {
        viewModelScope.launch { savedZoneDao.delete(zone) }
    }

    fun armAlarm() {
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            _uiState.update { it.copy(showPermissionsSheet = true) }
            return
        }

        val state = _uiState.value
        val dest = state.selectedDestination ?: return
        val settings = userSettings.value

        val target = ActiveTarget(
            name = state.destinationName,
            latitude = dest.latitude,
            longitude = dest.longitude,
            radiusMeters = state.radiusMeters.toDouble(),
            transportMode = state.selectedTransportMode,
            vibrationOnly = state.vibrationOnly,
            dynamicSpeedRadiusEnabled = settings.dynamicSpeedRadiusEnabled,
            snoozeDurationSeconds = settings.snoozeDurationSeconds,
            backupInnerRadiusMeters = settings.backupInnerRadiusMeters,
            maxAccuracyMeters = settings.maxAccuracyMeters
        )

        // Save to recent zones
        viewModelScope.launch {
            val existing = savedZoneDao.findNear(dest.latitude, dest.longitude)
            if (existing != null) {
                savedZoneDao.update(
                    existing.copy(
                        name = state.destinationName,
                        radiusMeters = state.radiusMeters,
                        transportModeName = state.selectedTransportMode.name,
                        vibrationOnly = state.vibrationOnly,
                        lastUsedAt = System.currentTimeMillis()
                    )
                )
            } else {
                savedZoneDao.insert(
                    SavedZoneEntity(
                        name = state.destinationName,
                        subtitle = state.destinationSubtitle,
                        latitude = dest.latitude,
                        longitude = dest.longitude,
                        radiusMeters = state.radiusMeters,
                        transportModeName = state.selectedTransportMode.name,
                        vibrationOnly = state.vibrationOnly,
                        isFavorite = false
                    )
                )
            }
        }

        // Opportunistically cache offline vector tiles around destination
        if (settings.autoCacheOfflineTiles) {
            val systemDark = (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val isDark = when (settings.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
            }
            val styleUrl = if (isDark) OPENFREEMAP_DARK_STYLE else OPENFREEMAP_LIBERTY_STYLE
            offlineRegionManager.cacheAroundDestination(
                center = dest,
                radiusMeters = state.radiusMeters.toDouble(),
                label = state.destinationName,
                styleUrl = styleUrl
            )
        }

        val intent = LocationTrackingService.buildStartIntent(appContext, target)
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun disarmAlarm() {
        appContext.startService(LocationTrackingService.buildStopIntent(appContext))
    }

    fun triggerTestAlarm() {
        val intent = LocationTrackingService.buildTestAlarmIntent(
            appContext,
            vibrationOnly = _uiState.value.vibrationOnly
        )
        // Use startService (app is in foreground) so testing never requires FGS location permission
        appContext.startService(intent)
    }

    fun checkForUpdates(manual: Boolean) {
        if (!updateChecker.isConfigured) {
            if (manual) {
                _uiState.update {
                    it.copy(updateCheckMessage = "Configure STOP_ALERT_GITHUB_OWNER in gradle.properties to enable release checks.")
                }
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingUpdate = true, updateCheckMessage = null) }
            updateChecker.checkForUpdate()
                .onSuccess { release ->
                    val dismissed = userSettings.value.dismissedUpdateTag
                    val showBanner = release != null && (manual || release.tagName != dismissed)
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = if (showBanner) release else null,
                            updateCheckMessage = when {
                                release != null -> "Update ${release.tagName} is available!"
                                manual -> "You are on the latest version (v${BuildConfig.VERSION_NAME})."
                                else -> null
                            }
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateCheckMessage = if (manual) "Update check failed: ${err.message}" else null
                        )
                    }
                }
        }
    }

    fun dismissUpdateBanner() {
        val tag = _uiState.value.availableUpdate?.tagName ?: return
        _uiState.update { it.copy(availableUpdate = null) }
        viewModelScope.launch { preferences.setDismissedUpdateTag(tag) }
    }

    fun setShowFavorites(show: Boolean) {
        _uiState.update { it.copy(showFavoritesSheet = show) }
    }

    fun setShowSettings(show: Boolean) {
        _uiState.update { it.copy(showSettingsScreen = show) }
    }

    fun setShowPermissions(show: Boolean) {
        _uiState.update { it.copy(showPermissionsSheet = show) }
        if (!show) {
            viewModelScope.launch { preferences.setOnboardingCompleted(true) }
        }
    }

    private fun checkIfFavorite(point: GeoPoint) {
        viewModelScope.launch {
            val existing = savedZoneDao.findNear(point.latitude, point.longitude)
            _uiState.update { it.copy(isCurrentDestinationFavorite = existing?.isFavorite == true) }
        }
    }
}
