package com.stopalert.app.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class SearchPlace(
    val name: String,
    val subtitle: String,
    val latitude: Double,
    val longitude: Double,
    val routes: List<StopRoute> = emptyList()
)

@Serializable
internal data class PhotonResponse(
    val features: List<PhotonFeature> = emptyList()
)

@Serializable
internal data class PhotonFeature(
    val geometry: PhotonGeometry,
    val properties: PhotonProperties
)

@Serializable
internal data class PhotonGeometry(
    val coordinates: List<Double> // [lon, lat]
)

@Serializable
internal data class PhotonProperties(
    val name: String? = null,
    val street: String? = null,
    val housenumber: String? = null,
    val city: String? = null,
    val state: String? = null,
    val country: String? = null,
    val countrycode: String? = null,
    val postcode: String? = null,
    val osm_key: String? = null,
    val osm_value: String? = null
)

class PhotonGeocoder(
    private val client: OkHttpClient = defaultClient(),
    private val userAgent: String = "StopAlert/1.0 (Android; OpenSource)"
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(
        query: String,
        biasLat: Double? = null,
        biasLon: Double? = null,
        limit: Int = 8,
        hungaryOnly: Boolean = true
    ): Result<List<SearchPlace>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())

        runCatching {
            val urlBuilder = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
                .addQueryParameter("q", trimmed)
                .addQueryParameter("limit", limit.toString())

            if (hungaryOnly) {
                urlBuilder.addQueryParameter("bbox", HUNGARY_BBOX)
            }

            if (biasLat != null && biasLon != null) {
                urlBuilder.addQueryParameter("lat", biasLat.toString())
                urlBuilder.addQueryParameter("lon", biasLon.toString())
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("Photon search failed with HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                parseResponse(body, hungaryOnly = hungaryOnly)
            }
        }
    }

    internal fun parseResponse(jsonString: String, hungaryOnly: Boolean = false): List<SearchPlace> {
        if (jsonString.isBlank()) return emptyList()
        val parsed = json.decodeFromString<PhotonResponse>(jsonString)

        val ranked = parsed.features.mapNotNull { feature ->
            val coords = feature.geometry.coordinates
            if (coords.size < 2) return@mapNotNull null
            val lon = coords[0]
            val lat = coords[1]
            val p = feature.properties

            if (hungaryOnly) {
                val isHuCode = p.countrycode.equals("HU", ignoreCase = true)
                val inHuBox = HungaryTransitStopsApi.isInsideHungary(lat, lon)
                if (!isHuCode && !inHuBox) return@mapNotNull null
                if (p.countrycode != null && !isHuCode) return@mapNotNull null
            }

            val streetFull = listOfNotNull(p.street, p.housenumber).joinToString(" ").trim()
            val primaryName = p.name?.takeIf { it.isNotBlank() }
                ?: streetFull.takeIf { it.isNotBlank() }
                ?: p.city?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val stopLabel = transitLabelFor(p.osm_key, p.osm_value)
            val subtitleParts = buildList {
                if (stopLabel != null) add(stopLabel)
                if (streetFull.isNotBlank() && streetFull != primaryName) add(streetFull)
                p.city?.takeIf { it.isNotBlank() && it != primaryName }?.let { add(it) }
                p.state?.takeIf { it.isNotBlank() && it != p.city }?.let { add(it) }
                p.country?.takeIf { it.isNotBlank() }?.let { add(it) }
            }

            val isStop = stopLabel != null
            isStop to SearchPlace(
                name = primaryName,
                subtitle = subtitleParts.joinToString(", "),
                latitude = lat,
                longitude = lon
            )
        }

        // Show transit stops first when relevance is comparable
        return ranked.sortedByDescending { it.first }.map { it.second }
    }

    companion object {
        const val HUNGARY_BBOX = "16.113,45.737,22.897,48.585"

        internal fun transitLabelFor(osmKey: String?, osmValue: String?): String? {
            return when {
                osmValue == "bus_stop" -> "Buszmegálló"
                osmValue == "tram_stop" -> "Villamosmegálló"
                osmValue == "subway_entrance" || osmValue == "subway" -> "Metróállomás"
                osmValue == "station" && osmKey == "railway" -> "Vasútállomás"
                osmValue == "halt" && osmKey == "railway" -> "Vasúti megálló"
                osmValue == "trolleybus" -> "Trolimegálló"
                osmKey == "public_transport" && (osmValue == "stop_position" || osmValue == "platform") -> "Tömegközlekedési megálló"
                else -> null
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
