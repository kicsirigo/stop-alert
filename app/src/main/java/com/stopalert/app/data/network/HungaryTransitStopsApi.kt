package com.stopalert.app.data.network

import com.stopalert.app.domain.TransportMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.math.floor

enum class TransitStopType(
    val displayLabel: String,
    val suggestedMode: TransportMode,
    val hexColor: String
) {
    BUS("Buszmegálló", TransportMode.BUS, "#38BDF8"),
    RAIL("Vasútállomás", TransportMode.TRAIN, "#F97316"),
    HEV("HÉV megálló", TransportMode.TRAM_METRO, "#821066"),
    TRAM("Villamosmegálló", TransportMode.TRAM_METRO, "#FACC15"),
    METRO("Metróállomás", TransportMode.TRAM_METRO, "#005CA5"),
    TROLLEY("Trolimegálló", TransportMode.BUS, "#FB7185")
}

data class StopRoute(
    val line: String,
    val destination: String = ""
)

data class TransitStop(
    val id: Long,
    val name: String,
    val type: TransitStopType,
    val latitude: Double,
    val longitude: Double,
    val routes: List<StopRoute> = emptyList(),
    val colorHex: String = type.hexColor
)

@Serializable
internal data class OverpassResponse(
    val elements: List<OverpassElement> = emptyList()
)

@Serializable
internal data class OverpassElement(
    val id: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val tags: Map<String, String> = emptyMap()
)

/**
 * Fetches local and intercity public transit stops strictly inside Hungary via Overpass API.
 * Covers Volánbusz / BKK / regional bus stops, MÁV / GYSEV rail, HÉV, tram, metro, and trolley.
 */
class HungaryTransitStopsApi(
    private val client: OkHttpClient = defaultClient(),
    private val endpoints: List<String> = DEFAULT_ENDPOINTS
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cellCache = LinkedHashMap<String, List<TransitStop>>(40, 0.75f, true)

    suspend fun fetchStopsInViewport(
        south: Double,
        west: Double,
        north: Double,
        east: Double
    ): Result<List<TransitStop>> = withContext(Dispatchers.IO) {
        val clipped = clipToHungary(south, west, north, east)
            ?: return@withContext Result.success(emptyList())

        val (cSouth, cWest, cNorth, cEast) = clipped
        val cellKey = buildCellKey(cSouth, cWest, cNorth, cEast)
        synchronized(cellCache) {
            cellCache[cellKey]?.let { return@withContext Result.success(it) }
        }

        val query = buildOverpassQuery(cSouth, cWest, cNorth, cEast)
        var lastError: Throwable? = null

        for (endpoint in endpoints) {
            val attempt = runCatching {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("User-Agent", "StopAlert/1.0 (Android; Hungary Transit)")
                    .post(query.toRequestBody("application/x-www-form-urlencoded; charset=utf-8".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        error("Overpass HTTP ${response.code} from $endpoint")
                    }
                    val body = response.body?.string().orEmpty()
                    parseResponse(body)
                }
            }
            if (attempt.isSuccess) {
                val stops = attempt.getOrThrow()
                synchronized(cellCache) {
                    if (cellCache.size >= MAX_CACHE_CELLS) {
                        val eldest = cellCache.entries.iterator().next().key
                        cellCache.remove(eldest)
                    }
                    cellCache[cellKey] = stops
                }
                return@withContext Result.success(stops)
            } else {
                lastError = attempt.exceptionOrNull()
            }
        }

        Result.failure(lastError ?: IllegalStateException("Overpass query failed"))
    }

    internal fun parseResponse(jsonString: String): List<TransitStop> {
        if (jsonString.isBlank()) return emptyList()
        val parsed = json.decodeFromString<OverpassResponse>(jsonString)
        val seen = HashSet<String>()

        return parsed.elements.mapNotNull { el ->
            val lat = el.lat ?: return@mapNotNull null
            val lon = el.lon ?: return@mapNotNull null
            if (!isInsideHungary(lat, lon)) return@mapNotNull null

            val name = el.tags["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val type = classifyStop(el.tags) ?: return@mapNotNull null

            // Deduplicate identical stop names within ~45m grid
            val dedupKey = "${name.lowercase()}_${type.name}_${(lat * 2200).toInt()}_${(lon * 2200).toInt()}"
            if (!seen.add(dedupKey)) return@mapNotNull null

            TransitStop(
                id = el.id,
                name = name,
                type = type,
                latitude = lat,
                longitude = lon
            )
        }
    }

    companion object {
        const val HU_MIN_LAT = 45.737
        const val HU_MAX_LAT = 48.585
        const val HU_MIN_LON = 16.113
        const val HU_MAX_LON = 22.897

        private const val MAX_CACHE_CELLS = 40
        private const val MAX_BBOX_SPAN_DEG = 0.20

        val DEFAULT_ENDPOINTS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )

        fun isInsideHungary(lat: Double, lon: Double): Boolean {
            return lat in HU_MIN_LAT..HU_MAX_LAT && lon in HU_MIN_LON..HU_MAX_LON
        }

        internal fun clipToHungary(
            south: Double,
            west: Double,
            north: Double,
            east: Double
        ): DoubleArray? {
            val s = maxOf(south, HU_MIN_LAT)
            val w = maxOf(west, HU_MIN_LON)
            val n = minOf(north, HU_MAX_LAT)
            val e = minOf(east, HU_MAX_LON)
            if (s >= n || w >= e) return null

            // Keep query bounded around center if user zooms out slightly
            val cLat = (s + n) / 2.0
            val cLon = (w + e) / 2.0
            val halfSpan = MAX_BBOX_SPAN_DEG / 2.0
            return doubleArrayOf(
                maxOf(s, cLat - halfSpan),
                maxOf(w, cLon - halfSpan),
                minOf(n, cLat + halfSpan),
                minOf(e, cLon + halfSpan)
            )
        }

        internal fun buildOverpassQuery(south: Double, west: Double, north: Double, east: Double): String {
            val bbox = String.format(java.util.Locale.US, "%.4f,%.4f,%.4f,%.4f", south, west, north, east)
            return "data=[out:json][timeout:12];(" +
                "node[\"highway\"=\"bus_stop\"]($bbox);" +
                "node[\"railway\"~\"^(station|halt|tram_stop|subway_entrance)$\"]($bbox);" +
                "node[\"public_transport\"=\"stop_position\"]($bbox);" +
                ");out body 300;"
        }

        internal fun classifyStop(tags: Map<String, String>): TransitStopType? {
            val railway = tags["railway"]
            val highway = tags["highway"]
            val pt = tags["public_transport"]

            return when {
                railway == "subway_entrance" || tags["subway"] == "yes" -> TransitStopType.METRO
                railway == "tram_stop" || tags["tram"] == "yes" -> TransitStopType.TRAM
                railway == "station" || railway == "halt" || tags["train"] == "yes" -> TransitStopType.RAIL
                tags["trolleybus"] == "yes" -> TransitStopType.TROLLEY
                highway == "bus_stop" || tags["bus"] == "yes" || pt == "stop_position" -> TransitStopType.BUS
                else -> null
            }
        }

        private fun buildCellKey(s: Double, w: Double, n: Double, e: Double): String {
            fun q(v: Double) = floor(v * 50.0).toInt()
            return "${q(s)}_${q(w)}_${q(n)}_${q(e)}"
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
