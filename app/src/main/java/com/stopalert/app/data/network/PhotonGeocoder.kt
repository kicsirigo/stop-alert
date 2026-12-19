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
    val longitude: Double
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
    val postcode: String? = null,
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
        limit: Int = 6
    ): Result<List<SearchPlace>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext Result.success(emptyList())

        runCatching {
            val urlBuilder = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
                .addQueryParameter("q", trimmed)
                .addQueryParameter("limit", limit.toString())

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
                parseResponse(body)
            }
        }
    }

    internal fun parseResponse(jsonString: String): List<SearchPlace> {
        if (jsonString.isBlank()) return emptyList()
        val parsed = json.decodeFromString<PhotonResponse>(jsonString)
        return parsed.features.mapNotNull { feature ->
            val coords = feature.geometry.coordinates
            if (coords.size < 2) return@mapNotNull null
            val lon = coords[0]
            val lat = coords[1]
            val p = feature.properties

            val streetFull = listOfNotNull(p.street, p.housenumber).joinToString(" ").trim()
            val primaryName = p.name?.takeIf { it.isNotBlank() }
                ?: streetFull.takeIf { it.isNotBlank() }
                ?: p.city?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null

            val subtitleParts = buildList {
                if (streetFull.isNotBlank() && streetFull != primaryName) add(streetFull)
                p.city?.takeIf { it.isNotBlank() && it != primaryName }?.let { add(it) }
                p.state?.takeIf { it.isNotBlank() && it != p.city }?.let { add(it) }
                p.country?.takeIf { it.isNotBlank() }?.let { add(it) }
            }

            SearchPlace(
                name = primaryName,
                subtitle = subtitleParts.joinToString(", "),
                latitude = lat,
                longitude = lon
            )
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
