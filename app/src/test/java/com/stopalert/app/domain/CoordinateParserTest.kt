package com.stopalert.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinateParserTest {

    @Test
    fun parsesPlainCommaAndSpaceSeparatedCoords() {
        val c1 = CoordinateParser.parseLatLon("47.4979, 19.0402")
        assertNotNull(c1)
        assertEquals(47.4979, c1!!.latitude, 1e-6)
        assertEquals(19.0402, c1.longitude, 1e-6)

        val c2 = CoordinateParser.parseLatLon("46.2530 20.1414")
        assertNotNull(c2)
        assertEquals(46.2530, c2!!.latitude, 1e-6)
        assertEquals(20.1414, c2.longitude, 1e-6)
    }

    @Test
    fun parsesGoogleMapsUrls() {
        val c1 = CoordinateParser.parseLatLon("https://www.google.com/maps/@47.5012,19.0554,16z")
        assertNotNull(c1)
        assertEquals(47.5012, c1!!.latitude, 1e-6)
        assertEquals(19.0554, c1.longitude, 1e-6)

        val c2 = CoordinateParser.parseLatLon("https://maps.google.com/?q=47.5200,19.0900")
        assertNotNull(c2)
        assertEquals(47.5200, c2!!.latitude, 1e-6)
        assertEquals(19.0900, c2.longitude, 1e-6)
    }

    @Test
    fun rejectsPlainTextAndOutOfRangeCoords() {
        assertNull(CoordinateParser.parseLatLon("Keleti pályaudvar"))
        assertNull(CoordinateParser.parseLatLon("99.0, 19.0"))
        assertNull(CoordinateParser.parseLatLon("47.5, 220.0"))
    }
}
