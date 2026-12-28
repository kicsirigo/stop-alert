package com.stopalert.app.ui.map

import android.graphics.Color
import android.graphics.RectF
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.stopalert.app.data.network.TransitStop
import com.stopalert.app.data.network.TransitStopType
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.domain.GeoPoint
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

const val OPENFREEMAP_LIBERTY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
const val OPENFREEMAP_DARK_STYLE = "https://tiles.openfreemap.org/styles/dark"

private const val SOURCE_HU_MASK = "stop-alert-hu-mask-source"
private const val SOURCE_ZONE = "stop-alert-zone-source"
private const val SOURCE_BACKUP_ZONE = "stop-alert-backup-zone-source"
private const val SOURCE_TRANSIT_LINES = "stop-alert-transit-lines-source"
private const val SOURCE_TRANSIT_STOPS = "stop-alert-transit-stops-source"
private const val SOURCE_TARGET_PIN = "stop-alert-target-pin-source"
private const val SOURCE_USER_LOC = "stop-alert-user-loc-source"

private const val LAYER_HU_OUTSIDE_MASK = "stop-alert-hu-outside-mask"
private const val LAYER_HU_BORDER = "stop-alert-hu-border"
private const val LAYER_ZONE_FILL = "stop-alert-zone-fill"
private const val LAYER_ZONE_STROKE = "stop-alert-zone-stroke"
private const val LAYER_BACKUP_STROKE = "stop-alert-backup-stroke"
private const val LAYER_TRANSIT_LINES = "stop-alert-transit-lines"
private const val LAYER_TRANSIT_STOPS_CIRCLE = "stop-alert-transit-stops-circle"
private const val LAYER_TRANSIT_STOPS_LABEL = "stop-alert-transit-stops-label"
private const val LAYER_TARGET_HALO = "stop-alert-target-halo"
private const val LAYER_TARGET_CORE = "stop-alert-target-core"
private const val LAYER_USER_HALO = "stop-alert-user-halo"
private const val LAYER_USER_CORE = "stop-alert-user-core"

data class MapViewport(
    val center: GeoPoint,
    val zoom: Double,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double
)

data class CameraMoveRequest(
    val target: GeoPoint,
    val zoom: Double = 13.5,
    val requestId: Long = System.nanoTime()
)

@Composable
fun MapLibreMapView(
    modifier: Modifier = Modifier,
    destination: GeoPoint?,
    radiusMeters: Double,
    backupInnerRadiusMeters: Double?,
    userLocation: GeoPoint?,
    transitStops: List<TransitStop>,
    transitLinesGeoJson: String?,
    hungaryMaskGeoJson: String?,
    showTransitStops: Boolean,
    isArmed: Boolean,
    darkTheme: Boolean,
    cameraRequest: CameraMoveRequest?,
    onMapTap: (GeoPoint) -> Unit,
    onTransitStopTap: (TransitStop) -> Unit = {},
    onMapViewportChanged: (MapViewport) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnMapTap by rememberUpdatedState(onMapTap)
    val latestOnTransitStopTap by rememberUpdatedState(onTransitStopTap)
    val latestOnViewportChanged by rememberUpdatedState(onMapViewportChanged)
    val latestTransitStops by rememberUpdatedState(transitStops)
    val latestShowStops by rememberUpdatedState(showTransitStops)
    val styleUrl = if (darkTheme) OPENFREEMAP_DARK_STYLE else OPENFREEMAP_LIBERTY_STYLE

    val mapView = remember {
        MapView(context).apply {
            onCreate(Bundle())
        }
    }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapLibreMap = map
            val density = context.resources.displayMetrics.density
            map.uiSettings.isCompassEnabled = true
            map.uiSettings.setCompassMargins(
                0,
                (120f * density).toInt(),
                (12f * density).toInt(),
                0
            )
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = false

            val hungaryBounds = LatLngBounds.Builder()
                .include(LatLng(45.737, 16.113))
                .include(LatLng(48.585, 22.897))
                .build()
            map.setLatLngBoundsForCameraTarget(hungaryBounds)
            map.setMinZoomPreference(6.5)

            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(47.1625, 19.5033)) // Hungary center until GPS lock
                .zoom(7.0)
                .build()

            map.addOnMapClickListener { latLng ->
                if (latestShowStops) {
                    val screenPt = map.projection.toScreenLocation(latLng)
                    val hitHalfPx = 22f * density
                    val hitBox = RectF(
                        screenPt.x - hitHalfPx,
                        screenPt.y - hitHalfPx,
                        screenPt.x + hitHalfPx,
                        screenPt.y + hitHalfPx
                    )
                    val features = runCatching {
                        map.queryRenderedFeatures(hitBox, LAYER_TRANSIT_STOPS_CIRCLE)
                    }.getOrNull().orEmpty()
                    val stopId = features.firstOrNull()?.getNumberProperty("stop_id")?.toLong()
                    val tappedStop = stopId?.let { id -> latestTransitStops.firstOrNull { it.id == id } }
                    if (tappedStop != null) {
                        latestOnTransitStopTap(tappedStop)
                        return@addOnMapClickListener true
                    }
                }
                latestOnMapTap(GeoPoint(latLng.latitude, latLng.longitude))
                true
            }

            map.addOnCameraIdleListener {
                val center = map.cameraPosition.target ?: return@addOnCameraIdleListener
                val bounds = map.projection.visibleRegion.latLngBounds
                latestOnViewportChanged(
                    MapViewport(
                        center = GeoPoint(center.latitude, center.longitude),
                        zoom = map.cameraPosition.zoom,
                        south = bounds.latitudeSouth,
                        west = bounds.longitudeWest,
                        north = bounds.latitudeNorth,
                        east = bounds.longitudeEast
                    )
                )
            }
        }
    }

    // Load or reload map style when theme changes
    LaunchedEffect(mapLibreMap, styleUrl, darkTheme) {
        val map = mapLibreMap ?: return@LaunchedEffect
        styleReady = false
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            if (darkTheme) {
                applyDarkThemeTint(style)
            } else {
                applyLightThemeTint(style)
            }
            setupOverlayLayers(style, darkTheme)
            styleReady = true
        }
    }

    // Update destination, geofence circle, and optional backup inner ring
    LaunchedEffect(styleReady, destination, radiusMeters, backupInnerRadiusMeters, isArmed) {
        val style = mapLibreMap?.style ?: return@LaunchedEffect
        if (!styleReady || !style.isFullyLoaded) return@LaunchedEffect

        val zoneSource = style.getSourceAs<GeoJsonSource>(SOURCE_ZONE)
        val backupSource = style.getSourceAs<GeoJsonSource>(SOURCE_BACKUP_ZONE)
        val pinSource = style.getSourceAs<GeoJsonSource>(SOURCE_TARGET_PIN)

        if (destination != null) {
            val polyPoints = GeoMath.circlePolygonPoints(
                destination.latitude,
                destination.longitude,
                radiusMeters
            ).map { Point.fromLngLat(it.longitude, it.latitude) }

            zoneSource?.setGeoJson(Feature.fromGeometry(Polygon.fromLngLats(listOf(polyPoints))))
            pinSource?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(destination.longitude, destination.latitude))
            )

            if (backupInnerRadiusMeters != null && backupInnerRadiusMeters > 0.0) {
                val innerPoints = GeoMath.circlePolygonPoints(
                    destination.latitude,
                    destination.longitude,
                    backupInnerRadiusMeters
                ).map { Point.fromLngLat(it.longitude, it.latitude) }
                backupSource?.setGeoJson(
                    Feature.fromGeometry(Polygon.fromLngLats(listOf(innerPoints)))
                )
            } else {
                backupSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            }

            val fillColor = if (isArmed) Color.parseColor("#EF4444") else Color.parseColor("#F59E0B")
            style.getLayerAs<FillLayer>(LAYER_ZONE_FILL)?.setProperties(
                PropertyFactory.fillColor(fillColor),
                PropertyFactory.fillOpacity(if (isArmed) 0.24f else 0.18f)
            )
            style.getLayerAs<LineLayer>(LAYER_ZONE_STROKE)?.setProperties(
                PropertyFactory.lineColor(fillColor)
            )
            style.getLayerAs<CircleLayer>(LAYER_TARGET_CORE)?.setProperties(
                PropertyFactory.circleColor(fillColor)
            )
        } else {
            val empty = FeatureCollection.fromFeatures(emptyArray())
            zoneSource?.setGeoJson(empty)
            backupSource?.setGeoJson(empty)
            pinSource?.setGeoJson(empty)
        }
    }

    // Mask everything outside Hungary's exact country border so only Hungary's map is visible
    LaunchedEffect(styleReady, hungaryMaskGeoJson) {
        val style = mapLibreMap?.style ?: return@LaunchedEffect
        if (!styleReady || !style.isFullyLoaded) return@LaunchedEffect
        val maskSource = style.getSourceAs<GeoJsonSource>(SOURCE_HU_MASK)
        if (!hungaryMaskGeoJson.isNullOrBlank()) {
            maskSource?.setGeoJson(hungaryMaskGeoJson)
        }
    }

    // Update Metro & HÉV highlight line routes
    LaunchedEffect(styleReady, transitLinesGeoJson, showTransitStops) {
        val style = mapLibreMap?.style ?: return@LaunchedEffect
        if (!styleReady || !style.isFullyLoaded) return@LaunchedEffect
        val lineSource = style.getSourceAs<GeoJsonSource>(SOURCE_TRANSIT_LINES)
        if (!showTransitStops || transitLinesGeoJson.isNullOrBlank()) {
            lineSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        } else {
            lineSource?.setGeoJson(transitLinesGeoJson)
        }
    }

    // Update Hungarian public transit stops GeoJSON layer
    LaunchedEffect(styleReady, transitStops, showTransitStops) {
        val style = mapLibreMap?.style ?: return@LaunchedEffect
        if (!styleReady || !style.isFullyLoaded) return@LaunchedEffect
        val stopSource = style.getSourceAs<GeoJsonSource>(SOURCE_TRANSIT_STOPS)
        if (!showTransitStops || transitStops.isEmpty()) {
            stopSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            return@LaunchedEffect
        }
        val features = transitStops.map { stop ->
            val f = Feature.fromGeometry(Point.fromLngLat(stop.longitude, stop.latitude))
            f.addNumberProperty("stop_id", stop.id)
            f.addStringProperty("name", stop.name)
            f.addStringProperty("color", stop.colorHex)
            f.addNumberProperty(
                "radius",
                when (stop.type) {
                    TransitStopType.METRO, TransitStopType.HEV -> 7.5
                    TransitStopType.RAIL -> 7.0
                    else -> 6.0
                }
            )
            f
        }
        stopSource?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    // Update user location dot
    LaunchedEffect(styleReady, userLocation) {
        val style = mapLibreMap?.style ?: return@LaunchedEffect
        if (!styleReady || !style.isFullyLoaded) return@LaunchedEffect
        val userSource = style.getSourceAs<GeoJsonSource>(SOURCE_USER_LOC)
        if (userLocation != null) {
            userSource?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(userLocation.longitude, userLocation.latitude))
            )
        } else {
            userSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
        }
    }

    // Animate camera on explicit request (search selection, My Location, favorite)
    LaunchedEffect(mapLibreMap, cameraRequest?.requestId) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val req = cameraRequest ?: return@LaunchedEffect
        map.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(req.target.latitude, req.target.longitude),
                req.zoom
            ),
            650
        )
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier
    )
}

private fun applyDarkThemeTint(style: Style) {
    val landColor = Color.parseColor("#162033")
    val waterColor = Color.parseColor("#1D3557")
    val parkColor = Color.parseColor("#152E28")
    val landuseColor = Color.parseColor("#192438")
    val buildingColor = Color.parseColor("#24344D")
    val majorRoadColor = Color.parseColor("#D97706")
    val midRoadColor = Color.parseColor("#64748B")
    val minorRoadColor = Color.parseColor("#475569")
    val railColor = Color.parseColor("#94A3B8")
    val labelText = Color.parseColor("#CBD5E1")
    val labelHalo = Color.parseColor("#0F172A")

    for (layer in style.layers) {
        val id = layer.id.lowercase()
        when (layer) {
            is BackgroundLayer -> {
                layer.setProperties(PropertyFactory.backgroundColor(landColor))
            }
            is FillLayer -> {
                when {
                    id.contains("water") -> layer.setProperties(PropertyFactory.fillColor(waterColor))
                    id.contains("building") -> layer.setProperties(
                        PropertyFactory.fillColor(buildingColor),
                        PropertyFactory.fillOpacity(0.9f)
                    )
                    id.contains("park") || id.contains("grass") || id.contains("wood") ||
                        id.contains("forest") || id.contains("landcover") -> {
                        layer.setProperties(PropertyFactory.fillColor(parkColor))
                    }
                    id.contains("landuse") || id.contains("residential") || id.contains("commercial") -> {
                        layer.setProperties(PropertyFactory.fillColor(landuseColor))
                    }
                }
            }
            is LineLayer -> {
                when {
                    isFootwayOrPathLayer(id) -> {
                        layer.minZoom = 16.0f
                        layer.setProperties(
                            PropertyFactory.lineColor(Color.parseColor("#334155")),
                            PropertyFactory.lineOpacity(0.32f)
                        )
                    }
                    id.contains("waterway") -> layer.setProperties(
                        PropertyFactory.lineColor(Color.parseColor("#2563EB")),
                        PropertyFactory.lineOpacity(0.55f)
                    )
                    id.contains("motorway") || id.contains("trunk") -> {
                        layer.setProperties(PropertyFactory.lineColor(majorRoadColor))
                    }
                    id.contains("primary") -> {
                        layer.setProperties(PropertyFactory.lineColor(Color.parseColor("#B45309")))
                    }
                    id.contains("secondary") || id.contains("tertiary") -> {
                        layer.setProperties(PropertyFactory.lineColor(midRoadColor))
                    }
                    id.contains("rail") || id.contains("transit") -> {
                        layer.setProperties(PropertyFactory.lineColor(railColor))
                    }
                    id.contains("road") || id.contains("highway") || id.contains("street") ||
                        id.contains("bridge") || id.contains("tunnel") -> {
                        layer.setProperties(PropertyFactory.lineColor(minorRoadColor))
                    }
                }
            }
            is SymbolLayer -> {
                layer.setProperties(
                    PropertyFactory.textColor(labelText),
                    PropertyFactory.textHaloColor(labelHalo),
                    PropertyFactory.textHaloWidth(1.2f)
                )
            }
        }
    }
}

private fun applyLightThemeTint(style: Style) {
    style.getLayerAs<BackgroundLayer>("background")?.setProperties(
        PropertyFactory.backgroundColor(Color.parseColor("#F1F5F9"))
    )
    style.getLayerAs<FillLayer>("water")?.setProperties(
        PropertyFactory.fillColor(Color.parseColor("#BFDBFE"))
    )
    for (layer in style.layers) {
        if (layer is LineLayer && isFootwayOrPathLayer(layer.id.lowercase())) {
            layer.minZoom = 16.0f
            layer.setProperties(
                PropertyFactory.lineColor(Color.parseColor("#94A3B8")),
                PropertyFactory.lineOpacity(0.32f)
            )
        }
    }
}

private fun isFootwayOrPathLayer(layerId: String): Boolean {
    return layerId.contains("path") ||
        layerId.contains("footway") ||
        layerId.contains("pedestrian") ||
        layerId.contains("steps") ||
        layerId.contains("cycleway") ||
        layerId.contains("track") ||
        layerId.contains("sidewalk")
}

private fun setupOverlayLayers(style: Style, darkTheme: Boolean) {
    val empty = FeatureCollection.fromFeatures(emptyArray())
    if (style.getSource(SOURCE_HU_MASK) == null) {
        style.addSource(GeoJsonSource(SOURCE_HU_MASK, empty))
    }
    if (style.getSource(SOURCE_ZONE) == null) {
        style.addSource(GeoJsonSource(SOURCE_ZONE, empty))
    }
    if (style.getSource(SOURCE_BACKUP_ZONE) == null) {
        style.addSource(GeoJsonSource(SOURCE_BACKUP_ZONE, empty))
    }
    if (style.getSource(SOURCE_TRANSIT_LINES) == null) {
        style.addSource(GeoJsonSource(SOURCE_TRANSIT_LINES, empty))
    }
    if (style.getSource(SOURCE_TRANSIT_STOPS) == null) {
        style.addSource(GeoJsonSource(SOURCE_TRANSIT_STOPS, empty))
    }
    if (style.getSource(SOURCE_TARGET_PIN) == null) {
        style.addSource(GeoJsonSource(SOURCE_TARGET_PIN, empty))
    }
    if (style.getSource(SOURCE_USER_LOC) == null) {
        style.addSource(GeoJsonSource(SOURCE_USER_LOC, empty))
    }

    // Solid theme-matched mask outside Hungary's border (hides all neighboring countries)
    if (style.getLayer(LAYER_HU_OUTSIDE_MASK) == null) {
        style.addLayer(
            FillLayer(LAYER_HU_OUTSIDE_MASK, SOURCE_HU_MASK).apply {
                setFilter(Expression.eq(Expression.get("role"), Expression.literal("mask")))
                setProperties(
                    PropertyFactory.fillColor(
                        Color.parseColor(if (darkTheme) "#0F172A" else "#F1F5F9")
                    ),
                    PropertyFactory.fillOpacity(1.0f)
                )
            }
        )
    }
    if (style.getLayer(LAYER_HU_BORDER) == null) {
        style.addLayer(
            LineLayer(LAYER_HU_BORDER, SOURCE_HU_MASK).apply {
                setFilter(Expression.eq(Expression.get("role"), Expression.literal("border")))
                setProperties(
                    PropertyFactory.lineColor(
                        Color.parseColor(if (darkTheme) "#475569" else "#94A3B8")
                    ),
                    PropertyFactory.lineWidth(2.0f),
                    PropertyFactory.lineOpacity(0.9f)
                )
            }
        )
    }

    if (style.getLayer(LAYER_ZONE_FILL) == null) {
        style.addLayer(
            FillLayer(LAYER_ZONE_FILL, SOURCE_ZONE).withProperties(
                PropertyFactory.fillColor(Color.parseColor("#F59E0B")),
                PropertyFactory.fillOpacity(0.18f)
            )
        )
    }
    if (style.getLayer(LAYER_ZONE_STROKE) == null) {
        style.addLayer(
            LineLayer(LAYER_ZONE_STROKE, SOURCE_ZONE).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#F59E0B")),
                PropertyFactory.lineWidth(2.5f)
            )
        )
    }
    if (style.getLayer(LAYER_BACKUP_STROKE) == null) {
        style.addLayer(
            LineLayer(LAYER_BACKUP_STROKE, SOURCE_BACKUP_ZONE).withProperties(
                PropertyFactory.lineColor(Color.parseColor("#DC2626")),
                PropertyFactory.lineWidth(2.0f),
                PropertyFactory.lineDasharray(arrayOf(3f, 2f))
            )
        )
    }
    if (style.getLayer(LAYER_TRANSIT_LINES) == null) {
        style.addLayer(
            LineLayer(LAYER_TRANSIT_LINES, SOURCE_TRANSIT_LINES).withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(3.6f),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineCap("round"),
                PropertyFactory.lineJoin("round")
            )
        )
    }
    if (style.getLayer(LAYER_TRANSIT_STOPS_CIRCLE) == null) {
        style.addLayer(
            CircleLayer(LAYER_TRANSIT_STOPS_CIRCLE, SOURCE_TRANSIT_STOPS).withProperties(
                PropertyFactory.circleRadius(Expression.get("radius")),
                PropertyFactory.circleColor(Expression.get("color")),
                PropertyFactory.circleStrokeColor(
                    Color.parseColor(if (darkTheme) "#0F172A" else "#F8FAFC")
                ),
                PropertyFactory.circleStrokeWidth(1.8f)
            )
        )
    }
    if (style.getLayer(LAYER_TRANSIT_STOPS_LABEL) == null) {
        style.addLayer(
            SymbolLayer(LAYER_TRANSIT_STOPS_LABEL, SOURCE_TRANSIT_STOPS).apply {
                minZoom = 14.2f
                setProperties(
                    PropertyFactory.textField(Expression.get("name")),
                    PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                    PropertyFactory.textSize(10.5f),
                    PropertyFactory.textColor(
                        Color.parseColor(if (darkTheme) "#E2E8F0" else "#0F172A")
                    ),
                    PropertyFactory.textHaloColor(
                        Color.parseColor(if (darkTheme) "#0F172A" else "#F8FAFC")
                    ),
                    PropertyFactory.textHaloWidth(1.3f),
                    PropertyFactory.textOffset(arrayOf(0f, 1.35f)),
                    PropertyFactory.textOptional(true)
                )
            }
        )
    }
    if (style.getLayer(LAYER_USER_HALO) == null) {
        style.addLayer(
            CircleLayer(LAYER_USER_HALO, SOURCE_USER_LOC).withProperties(
                PropertyFactory.circleRadius(14f),
                PropertyFactory.circleColor(Color.parseColor("#3B82F6")),
                PropertyFactory.circleOpacity(0.25f)
            )
        )
    }
    if (style.getLayer(LAYER_USER_CORE) == null) {
        style.addLayer(
            CircleLayer(LAYER_USER_CORE, SOURCE_USER_LOC).withProperties(
                PropertyFactory.circleRadius(6.5f),
                PropertyFactory.circleColor(Color.parseColor("#2563EB")),
                PropertyFactory.circleStrokeColor(Color.parseColor("#E2E8F0")),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }
    if (style.getLayer(LAYER_TARGET_HALO) == null) {
        style.addLayer(
            CircleLayer(LAYER_TARGET_HALO, SOURCE_TARGET_PIN).withProperties(
                PropertyFactory.circleRadius(12f),
                PropertyFactory.circleColor(Color.parseColor("#E2E8F0")),
                PropertyFactory.circleOpacity(0.9f)
            )
        )
    }
    if (style.getLayer(LAYER_TARGET_CORE) == null) {
        style.addLayer(
            CircleLayer(LAYER_TARGET_CORE, SOURCE_TARGET_PIN).withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor(Color.parseColor("#F59E0B"))
            )
        )
    }
}
