package com.stopalert.app.domain

object CoordinateParser {
    private val PLAIN_COORDS = Regex("""^\s*(-?\d{1,2}\.\d+)\s*[,;\s]\s*(-?\d{1,3}\.\d+)\s*$""")
    private val AT_COORDS = Regex("""@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)""")
    private val QUERY_COORDS = Regex("""[?&](?:q|ll|destination)=(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)""")

    fun parseLatLon(raw: String): GeoPoint? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        val match = PLAIN_COORDS.matchEntire(text)
            ?: AT_COORDS.find(text)
            ?: QUERY_COORDS.find(text)
            ?: return null

        val lat = match.groupValues[1].toDoubleOrNull() ?: return null
        val lon = match.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }
}
