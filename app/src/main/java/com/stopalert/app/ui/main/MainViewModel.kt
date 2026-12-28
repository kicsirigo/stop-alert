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
import com.stopalert.app.data.local.HungaryTransitRepository
import com.stopalert.app.data.local.SavedZoneEntity
import com.stopalert.app.data.local.StopAlertDatabase
import com.stopalert.app.data.network.GitHubUpdateChecker
import com.stopalert.app.data.network.HungaryTransitStopsApi
import com.stopalert.app.data.network.PhotonGeocoder
import com.stopalert.app.data.network.ReleaseUpdate
import com.stopalert.app.data.network.SearchPlace
import com.stopalert.app.data.network.StopRoute
import com.stopalert.app.data.network.TransitStop
import java.util.Locale
import com.stopalert.app.data.prefs.AppPreferences
import com.stopalert.app.data.prefs.AppThemeMode
import com.stopalert.app.data.prefs.UserSettings
import com.stopalert.app.domain.CoordinateParser
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.domain.GeoPoint
import com.stopalert.app.domain.GeofenceEvaluator
import com.stopalert.app.domain.TransportMode
import com.stopalert.app.service.ActiveTarget
import com.stopalert.app.service.AlarmPlayer
import com.stopalert.app.service.LocationTrackingService
import com.stopalert.app.service.TrackingState
import com.stopalert.app.service.TrackingStateHolder
import com.stopalert.app.ui.map.CameraMoveRequest
import com.stopalert.app.ui.map.MapViewport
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
    val selectedStopRoutes: List<StopRoute> = emptyList(),
    val selectedTransportMode: TransportMode = TransportMode.BUS,
    val radiusMeters: Int = TransportMode.BUS.defaultRadiusMeters,
    val vibrationOnly: Boolean = false,
    val backupTimerMinutes: Int? = null,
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
    val transitStops: List<TransitStop> = emptyList(),
    val transitLinesGeoJson: String? = null,
    val hungaryMaskGeoJson: String? = null,
    val showTransitStops: Boolean = true,
    val isLoadingStops: Boolean = false,
    val isPinMode: Boolean = false,
    val showRenamePinDialog: Boolean = false,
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
    private val transitRepository = HungaryTransitRepository(appContext)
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
    private var stopsJob: Job? = null
    private var lastViewport: MapViewport? = null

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

        viewModelScope.launch {
            val linesJson = transitRepository.loadTransitLinesGeoJson()
            val maskJson = transitRepository.loadHungaryMaskGeoJson()
            _uiState.update {
                it.copy(
                    transitLinesGeoJson = linesJson ?: it.transitLinesGeoJson,
                    hungaryMaskGeoJson = maskJson ?: it.hungaryMaskGeoJson
                )
            }
        }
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
            val inHungary = HungaryTransitStopsApi.isInsideHungary(point.latitude, point.longitude)
            _uiState.update { state ->
                state.copy(
                    userLocation = point,
                    cameraRequest = if (moveCamera && inHungary) CameraMoveRequest(point, zoom = 13.5) else state.cameraRequest
                )
            }
        }
    }

    fun onMapTap(point: GeoPoint) {
        if (trackingState.value !is TrackingState.Idle) return
        if (_uiState.value.isPinMode) return
        if (!HungaryTransitStopsApi.isInsideHungary(point.latitude, point.longitude)) return
        val formatted = String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)
        _uiState.update {
            it.copy(
                selectedDestination = point,
                destinationName = "Pinned Destination",
                destinationSubtitle = formatted,
                selectedStopRoutes = emptyList(),
                searchResults = emptyList()
            )
        }
        checkIfFavorite(point)
    }

    fun onSelectTransitStop(stop: TransitStop) {
        if (trackingState.value !is TrackingState.Idle) return
        val point = GeoPoint(stop.latitude, stop.longitude)
        val mode = stop.type.suggestedMode
        _uiState.update {
            it.copy(
                selectedDestination = point,
                destinationName = stop.name,
                destinationSubtitle = "${stop.type.displayLabel} • ${String.format(Locale.US, "%.4f, %.4f", stop.latitude, stop.longitude)}",
                selectedStopRoutes = stop.routes,
                selectedTransportMode = mode,
                radiusMeters = mode.defaultRadiusMeters,
                isPinMode = false,
                searchResults = emptyList()
            )
        }
        checkIfFavorite(point)
    }

    fun onMapViewportChanged(viewport: MapViewport) {
        lastViewport = viewport
        _uiState.update { it.copy(mapCenter = viewport.center) }
        if (_uiState.value.showTransitStops) {
            fetchStopsForViewport(viewport)
        }
    }

    fun toggleTransitStops() {
        val next = !_uiState.value.showTransitStops
        _uiState.update {
            it.copy(
                showTransitStops = next,
                transitStops = if (next) it.transitStops else emptyList()
            )
        }
        if (next) {
            lastViewport?.let { fetchStopsForViewport(it) }
        }
    }

    private fun fetchStopsForViewport(viewport: MapViewport) {
        stopsJob?.cancel()
        if (viewport.zoom < 12.0) {
            _uiState.update { it.copy(transitStops = emptyList(), isLoadingStops = false) }
            return
        }
        stopsJob = viewModelScope.launch {
            val stops = transitRepository.getStopsInViewport(
                south = viewport.south,
                west = viewport.west,
                north = viewport.north,
                east = viewport.east
            )
            _uiState.update { it.copy(transitStops = stops, isLoadingStops = false) }
        }
    }

    fun togglePinMode() {
        if (trackingState.value !is TrackingState.Idle) return
        _uiState.update { it.copy(isPinMode = !it.isPinMode) }
    }

    fun confirmCenterPin() {
        val center = _uiState.value.mapCenter ?: _uiState.value.userLocation ?: return
        val formatted = String.format(Locale.US, "%.4f, %.4f", center.latitude, center.longitude)
        _uiState.update {
            it.copy(
                selectedDestination = center,
                destinationName = "Pinned Destination",
                destinationSubtitle = formatted,
                isPinMode = false,
                showRenamePinDialog = true,
                searchResults = emptyList()
            )
        }
        checkIfFavorite(center)
    }

    fun setShowRenamePinDialog(show: Boolean) {
        _uiState.update { it.copy(showRenamePinDialog = show) }
    }

    fun renameDestination(newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isNotEmpty()) {
            _uiState.update { it.copy(destinationName = trimmed, showRenamePinDialog = false) }
        } else {
            _uiState.update { it.copy(showRenamePinDialog = false) }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query, searchError = null) }
        searchJob?.cancel()

        // Instant coordinate / Google Maps URL pinning (Hungary only, works offline!)
        val parsedCoord = CoordinateParser.parseLatLon(query)
            ?.takeIf { HungaryTransitStopsApi.isInsideHungary(it.latitude, it.longitude) }
        if (parsedCoord != null) {
            val formatted = String.format(Locale.US, "%.5f, %.5f", parsedCoord.latitude, parsedCoord.longitude)
            _uiState.update {
                it.copy(
                    searchResults = listOf(
                        SearchPlace(
                            name = "Pin: $formatted",
                            subtitle = "Koordináta kijelölése a térképen",
                            latitude = parsedCoord.latitude,
                            longitude = parsedCoord.longitude
                        )
                    ),
                    isSearching = false,
                    searchError = null
                )
            }
            return
        }

        if (query.trim().length < 2) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            val bias = _uiState.value.userLocation ?: _uiState.value.mapCenter
            // 1. Instant offline Hungarian transit stop matches
            val localStops = transitRepository.searchStops(
                query = query,
                biasLat = bias?.latitude,
                biasLon = bias?.longitude,
                limit = 5
            )
            _uiState.update { it.copy(searchResults = localStops, isSearching = true) }

            // 2. Debounced online Photon address search (Hungary only)
            delay(320L)
            val result = geocoder.search(
                query,
                biasLat = bias?.latitude,
                biasLon = bias?.longitude,
                hungaryOnly = true
            )
            result.onSuccess { remotePlaces ->
                val merged = (localStops + remotePlaces).distinctBy {
                    "${it.name.lowercase()}_${(it.latitude * 500).toInt()}_${(it.longitude * 500).toInt()}"
                }.take(8)
                _uiState.update {
                    it.copy(searchResults = merged, isSearching = false, searchError = null)
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        searchResults = localStops,
                        isSearching = false,
                        searchError = if (localStops.isEmpty()) (err.message ?: "Search unavailable offline") else null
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
                selectedStopRoutes = place.routes,
                searchQuery = place.name,
                searchResults = emptyList(),
                cameraRequest = CameraMoveRequest(point, zoom = 14.5)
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
                radiusMeters = mode.defaultRadiusMeters,
                backupTimerMinutes = if (mode == TransportMode.TRAM_METRO) it.backupTimerMinutes else null
            )
        }
    }

    fun onSelectBackupTimerMinutes(minutes: Int?) {
        _uiState.update { it.copy(backupTimerMinutes = minutes) }
    }

    fun suggestedMetroBackupMinutes(state: MainUiState): Int? {
        val user = state.userLocation ?: return null
        val dest = state.selectedDestination ?: return null
        val dist = GeoMath.distanceMeters(user.latitude, user.longitude, dest.latitude, dest.longitude)
        return GeofenceEvaluator.suggestMetroBackupMinutes(dist)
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
            maxAccuracyMeters = settings.maxAccuracyMeters,
            backupTimerMinutes = if (state.selectedTransportMode == TransportMode.TRAM_METRO) {
                state.backupTimerMinutes
            } else {
                null
            }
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
