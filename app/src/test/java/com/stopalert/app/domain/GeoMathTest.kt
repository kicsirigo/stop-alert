package com.stopalert.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoMathTest {

    @Test
    fun distanceMeters_zeroForSamePoint() {
        val d = GeoMath.distanceMeters(48.2082, 16.3738, 48.2082, 16.3738)
        assertEquals(0.0, d, 0.001)
    }

    @Test
    fun distanceMeters_viennaToGrazApprox144Km() {
        val d = GeoMath.distanceMeters(48.2082, 16.3738, 47.0707, 15.4395)
        assertEquals(144_500.0, d, 1_500.0)
    }

    @Test
    fun circlePolygonPoints_generatesClosedRingAtExpectedRadius() {
        val centerLat = 48.2082
        val centerLon = 16.3738
        val radius = 1000.0
        val points = GeoMath.circlePolygonPoints(centerLat, centerLon, radius, steps = 32)

        assertEquals(33, points.size)
        assertEquals(points.first().latitude, points.last().latitude, 1e-6)
        assertEquals(points.first().longitude, points.last().longitude, 1e-6)

        points.forEach { p ->
            val d = GeoMath.distanceMeters(centerLat, centerLon, p.latitude, p.longitude)
            assertEquals(radius, d, 5.0)
        }
    }

    @Test
    fun estimateEtaSeconds_handlesLowAndNormalSpeeds() {
        assertNull(GeoMath.estimateEtaSeconds(1000.0, null))
        assertNull(GeoMath.estimateEtaSeconds(1000.0, 0.3f))
        assertEquals(100L, GeoMath.estimateEtaSeconds(1000.0, 10.0f))
        assertEquals(0L, GeoMath.estimateEtaSeconds(0.0, 10.0f))
    }

    @Test
    fun formatDistanceAndEta_readableOutputs() {
        assertEquals("450 m", GeoMath.formatDistance(450.0))
        assertTrue(GeoMath.formatDistance(1500.0).endsWith("km"))
        assertEquals("—", GeoMath.formatEta(null))
        assertEquals("< 1 min", GeoMath.formatEta(45L))
        assertEquals("~5 min", GeoMath.formatEta(300L))
        assertEquals("~1h 15m", GeoMath.formatEta(4500L))
    }
}
