package com.stopalert.app.data.network

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotonGeocoderTest {

    @Test
    fun parsesPhotonGeoJsonFeatures() {
        val sampleJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [16.3738, 48.2082] },
                  "properties": {
                    "name": "Wien Hauptbahnhof",
                    "street": "Am Hauptbahnhof",
                    "housenumber": "1",
                    "city": "Vienna",
                    "country": "Austria"
                  }
                }
              ]
            }
        """.trimIndent()

        val geocoder = PhotonGeocoder()
        val results = geocoder.parseResponse(sampleJson)

        assertEquals(1, results.size)
        assertEquals("Wien Hauptbahnhof", results[0].name)
        assertEquals("Am Hauptbahnhof 1, Vienna, Austria", results[0].subtitle)
        assertEquals(48.2082, results[0].latitude, 1e-6)
        assertEquals(16.3738, results[0].longitude, 1e-6)
    }
}
