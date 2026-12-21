package com.stopalert.app.ui.map

import android.graphics.Color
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
import com.stopalert.app.domain.GeoMath
import com.stopalert.app.domain.GeoPoint
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

const val OPENFREEMAP_LIBERTY_STYLE = "https://tiles.openfreemap.org/styles/liberty"
const val OPENFREEMAP_DARK_STYLE = "https://tiles.openfreemap.org/styles/dark"

private const val SOURCE_ZONE = "stop-alert-zone-source"
private const val SOURCE_BACKUP_ZONE = "stop-alert-backup-zone-source"
private const val SOURCE_TARGET_PIN = "stop-alert-target-pin-source"
private const val SOURCE_USER_LOC = "stop-alert-user-loc-source"

private const val LAYER_ZONE_FILL = "stop-alert-zone-fill"
private const val LAYER_ZONE_STROKE = "stop-alert-zone-stroke"
private const val LAYER_BACKUP_STROKE = "stop-alert-backup-stroke"
private const val LAYER_TARGET_HALO = "stop-alert-target-halo"
private const val LAYER_TARGET_CORE = "stop-alert-target-core"
private const val LAYER_USER_HALO = "stop-alert-user-halo"
private const val LAYER_USER_CORE = "stop-alert-user-core"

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
    isArmed: Boolean,
    darkTheme: Boolean,
    cameraRequest: CameraMoveRequest?,
    onMapTap: (GeoPoint) -> Unit,
    onMapCenterChanged: (GeoPoint) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnMapTap by rememberUpdatedState(onMapTap)
    val latestOnMapCenterChanged by rememberUpdatedState(onMapCenterChanged)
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
            map.uiSettings.isCompassEnabled = true
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = false

            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(48.2082, 16.3738)) // Default Central Europe until GPS lock
                .zoom(11.0)
                .build()

            map.addOnMapClickListener { latLng ->
                latestOnMapTap(GeoPoint(latLng.latitude, latLng.longitude))
                true
            }

            map.addOnCameraIdleListener {
                val center = map.cameraPosition.target
                if (center != null) {
                    latestOnMapCenterChanged(GeoPoint(center.latitude, center.longitude))
                }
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
            }
            setupOverlayLayers(style)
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
    style.getLayerAs<BackgroundLayer>("background")?.setProperties(
        PropertyFactory.backgroundColor(Color.parseColor("#0F172A"))
    )
    style.getLayerAs<FillLayer>("water")?.setProperties(
        PropertyFactory.fillColor(Color.parseColor("#172554"))
    )
}

private fun setupOverlayLayers(style: Style) {
    val empty = FeatureCollection.fromFeatures(emptyArray())
    if (style.getSource(SOURCE_ZONE) == null) {
        style.addSource(GeoJsonSource(SOURCE_ZONE, empty))
    }
    if (style.getSource(SOURCE_BACKUP_ZONE) == null) {
        style.addSource(GeoJsonSource(SOURCE_BACKUP_ZONE, empty))
    }
    if (style.getSource(SOURCE_TARGET_PIN) == null) {
        style.addSource(GeoJsonSource(SOURCE_TARGET_PIN, empty))
    }
    if (style.getSource(SOURCE_USER_LOC) == null) {
        style.addSource(GeoJsonSource(SOURCE_USER_LOC, empty))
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
                PropertyFactory.circleStrokeColor(Color.WHITE),
                PropertyFactory.circleStrokeWidth(2.5f)
            )
        )
    }
    if (style.getLayer(LAYER_TARGET_HALO) == null) {
        style.addLayer(
            CircleLayer(LAYER_TARGET_HALO, SOURCE_TARGET_PIN).withProperties(
                PropertyFactory.circleRadius(12f),
                PropertyFactory.circleColor(Color.WHITE),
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
