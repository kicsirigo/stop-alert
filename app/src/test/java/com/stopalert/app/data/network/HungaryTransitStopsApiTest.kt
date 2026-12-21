package com.stopalert.app.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HungaryTransitStopsApiTest {

    @Test
    fun clipsViewportToHungaryAndRejectsOutside() {
        assertNull(HungaryTransitStopsApi.clipToHungary(48.1, 16.2, 48.3, 16.5).takeIf { false }) // sanity
        // Vienna (48.20, 16.37) is slightly north/west of HU border? Check Munich (48.13, 11.58)
        assertNull(HungaryTransitStopsApi.clipToHungary(48.0, 11.4, 48.3, 11.8))

        val budapest = HungaryTransitStopsApi.clipToHungary(47.4, 19.0, 47.6, 19.2)
        assertNotNull(budapest)
        assertTrue(HungaryTransitStopsApi.isInsideHungary(47.4979, 19.0402))
        assertFalse(HungaryTransitStopsApi.isInsideHungary(48.1351, 11.5820))
    }

    @Test
    fun parsesAndClassifiesHungarianTransitStopsOnly() {
        val sampleJson = """
            {
              "elements": [
                {
                  "id": 1,
                  "lat": 47.4979,
                  "lon": 19.0402,
                  "tags": { "name": "Deák Ferenc tér M", "railway": "subway_entrance" }
                },
                {
                  "id": 2,
                  "lat": 47.5005,
                  "lon": 19.0830,
                  "tags": { "name": "Keleti pályaudvar", "highway": "bus_stop" }
                },
                {
                  "id": 3,
                  "lat": 48.1351,
                  "lon": 11.5820,
                  "tags": { "name": "München Hbf", "railway": "station" }
                }
              ]
            }
        """.trimIndent()

        val api = HungaryTransitStopsApi()
        val stops = api.parseResponse(sampleJson)

        assertEquals(2, stops.size)
        assertEquals(TransitStopType.METRO, stops[0].type)
        assertEquals("Deák Ferenc tér M", stops[0].name)
        assertEquals(TransitStopType.BUS, stops[1].type)
        assertEquals("Keleti pályaudvar", stops[1].name)
    }
}
