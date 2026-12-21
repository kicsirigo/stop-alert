package com.stopalert.app.ui.map

import android.content.Context
import android.util.Log
import com.stopalert.app.domain.GeoPoint
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import kotlin.math.cos

/**
 * Caches OpenFreeMap vector tiles around the armed destination so the map remains readable
 * inside tunnels or rural dead zones (note: geofence distance and alarm logic are already 100% offline).
 */
class OfflineRegionManager(private val context: Context) {

    fun cacheAroundDestination(
        center: GeoPoint,
        radiusMeters: Double,
        label: String,
        styleUrl: String = OPENFREEMAP_LIBERTY_STYLE,
        onComplete: (Boolean) -> Unit = {}
    ) {
        try {
            val offlineManager = OfflineManager.getInstance(context)
            val padMeters = (radiusMeters * 2.0).coerceIn(2_500.0, 12_000.0)
            val latDelta = padMeters / 111_320.0
            val lonDelta = padMeters / (111_320.0 * cos(Math.toRadians(center.latitude)).coerceAtLeast(0.2))

            val bounds = LatLngBounds.Builder()
                .include(LatLng((center.latitude + latDelta).coerceAtMost(85.0), (center.longitude + lonDelta).coerceIn(-180.0, 180.0)))
                .include(LatLng((center.latitude - latDelta).coerceAtLeast(-85.0), (center.longitude - lonDelta).coerceIn(-180.0, 180.0)))
                .build()

            val definition = OfflineTilePyramidRegionDefinition(
                styleUrl,
                bounds,
                10.0,
                14.0,
                context.resources.displayMetrics.density
            )

            val metadata = label.toByteArray(Charsets.UTF_8)
            offlineManager.createOfflineRegion(
                definition,
                metadata,
                object : OfflineManager.CreateOfflineRegionCallback {
                    override fun onCreate(offlineRegion: OfflineRegion) {
                        offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                        offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                            override fun onStatusChanged(status: OfflineRegionStatus) {
                                if (status.isComplete) {
                                    offlineRegion.setObserver(null)
                                    onComplete(true)
                                }
                            }

                            override fun onError(error: OfflineRegionError) {
                                Log.w(TAG, "Offline region download error: ${error.reason} - ${error.message}")
                                offlineRegion.setObserver(null)
                                onComplete(false)
                            }

                            override fun mapboxTileCountLimitExceeded(limit: Long) {
                                Log.w(TAG, "Offline tile limit exceeded: $limit")
                                offlineRegion.setObserver(null)
                                onComplete(false)
                            }
                        })
                    }

                    override fun onError(error: String) {
                        Log.w(TAG, "Could not create offline region: $error")
                        onComplete(false)
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Offline tile caching skipped", e)
            onComplete(false)
        }
    }

    companion object {
        private const val TAG = "OfflineRegionManager"
    }
}
