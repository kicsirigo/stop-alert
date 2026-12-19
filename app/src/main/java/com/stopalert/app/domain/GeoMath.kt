package com.stopalert.app.domain

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

object GeoMath {
    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val MIN_SPEED_FOR_ETA_MPS = 0.8

    /**
     * Haversine great-circle distance in meters between two WGS84 coordinates.
     */
    fun distanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2)
        return 2.0 * EARTH_RADIUS_METERS * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    }

    /**
     * Generates a closed geodesic circle polygon around [centerLat], [centerLon]
     * with the given [radiusMeters] for rendering on MapLibre.
     */
    fun circlePolygonPoints(
        centerLat: Double,
        centerLon: Double,
        radiusMeters: Double,
        steps: Int = 64
    ): List<GeoPoint> {
        require(steps >= 8) { "steps must be at least 8" }
        val latRad = Math.toRadians(centerLat)
        val lonRad = Math.toRadians(centerLon)
        val angularDistance = radiusMeters / EARTH_RADIUS_METERS

        val points = ArrayList<GeoPoint>(steps + 1)
        for (i in 0..steps) {
            val bearing = 2.0 * Math.PI * (i.toDouble() / steps.toDouble())
            val destLat = asin(
                sin(latRad) * cos(angularDistance) +
                    cos(latRad) * sin(angularDistance) * cos(bearing)
            )
            val destLon = lonRad + atan2(
                sin(bearing) * sin(angularDistance) * cos(latRad),
                cos(angularDistance) - sin(latRad) * sin(destLat)
            )
            points.add(GeoPoint(Math.toDegrees(destLat), Math.toDegrees(destLon)))
        }
        return points
    }

    /**
     * Estimates time of arrival in seconds, or null if speed is too low / unreliable.
     */
    fun estimateEtaSeconds(distanceMeters: Double, speedMps: Float?): Long? {
        if (speedMps == null || speedMps < MIN_SPEED_FOR_ETA_MPS) return null
        if (distanceMeters <= 0.0) return 0L
        return (distanceMeters / speedMps.toDouble()).roundToLong()
    }

    fun formatDistance(meters: Double): String {
        return when {
            meters < 1000.0 -> "${meters.roundToLong()} m"
            meters < 10_000.0 -> String.format("%.2f km", meters / 1000.0)
            else -> String.format("%.1f km", meters / 1000.0)
        }
    }

    fun formatEta(etaSeconds: Long?): String {
        if (etaSeconds == null) return "—"
        val minutes = (etaSeconds / 60L).coerceAtLeast(0L)
        return when {
            etaSeconds < 60L -> "< 1 min"
            minutes < 60L -> "~$minutes min"
            else -> {
                val hours = minutes / 60L
                val remMin = minutes % 60L
                "~${hours}h ${remMin}m"
            }
        }
    }
}
