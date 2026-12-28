package com.stopalert.app.data.local

import android.content.Context
import android.util.Log
import com.stopalert.app.data.network.SearchPlace
import com.stopalert.app.data.network.StopRoute
import com.stopalert.app.data.network.TransitStop
import com.stopalert.app.data.network.TransitStopType
import com.stopalert.app.domain.GeoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import kotlin.math.floor

/**
 * 100% offline, instant repository of all Hungarian public transit stops
 * (Volánbusz, BKK, regional buses, MÁV, GYSEV, HÉV, tram, metro, trolley)
 * loaded lazily from bundled `assets/hu_transit_stops.tsv.gz`.
 */
class HungaryTransitRepository(
    private val openAssetStream: () -> InputStream,
    private val openLinesStream: (() -> InputStream)? = null,
    private val openBorderMaskStream: (() -> InputStream)? = null
) {
    constructor(context: Context) : this(
        openAssetStream = { context.applicationContext.assets.open(ASSET_NAME) },
        openLinesStream = { context.applicationContext.assets.open(LINES_ASSET_NAME) },
        openBorderMaskStream = { context.applicationContext.assets.open(BORDER_MASK_ASSET_NAME) }
    )

    private data class IndexedStop(
        val stop: TransitStop,
        val normalizedName: String
    )

    private val loadMutex = Mutex()

    @Volatile
    private var allStops: List<IndexedStop>? = null

    @Volatile
    private var spatialGrid: Map<Long, List<TransitStop>>? = null

    @Volatile
    private var cachedLinesGeoJson: String? = null

    @Volatile
    private var cachedBorderMaskGeoJson: String? = null

    suspend fun loadTransitLinesGeoJson(): String? {
        cachedLinesGeoJson?.let { return it }
        val opener = openLinesStream ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                opener().use { raw ->
                    GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
            }.onSuccess { text ->
                cachedLinesGeoJson = text
            }.onFailure { err ->
                Log.e(TAG, "Failed to load offline Metro/HÉV lines asset", err)
            }.getOrNull()
        }
    }

    suspend fun loadHungaryMaskGeoJson(): String? {
        cachedBorderMaskGeoJson?.let { return it }
        val opener = openBorderMaskStream ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                opener().use { raw ->
                    GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
            }.onSuccess { text ->
                cachedBorderMaskGeoJson = text
            }.onFailure { err ->
                Log.e(TAG, "Failed to load Hungary border mask asset", err)
            }.getOrNull()
        }
    }

    private suspend fun ensureLoaded() {
        if (allStops != null) return
        loadMutex.withLock {
            if (allStops != null) return
            withContext(Dispatchers.IO) {
                runCatching {
                    val loaded = openAssetStream().use { raw ->
                        GZIPInputStream(raw).use { gz ->
                            parseTsv(gz)
                        }
                    }
                    val grid = HashMap<Long, MutableList<TransitStop>>(4096)
                    for (item in loaded) {
                        val key = cellKey(item.stop.latitude, item.stop.longitude)
                        grid.getOrPut(key) { ArrayList(8) }.add(item.stop)
                    }
                    spatialGrid = grid
                    allStops = loaded
                }.onFailure { err ->
                    Log.e(TAG, "Failed to load offline Hungary transit stops asset", err)
                    spatialGrid = emptyMap()
                    allStops = emptyList()
                }
            }
        }
    }

    suspend fun getStopsInViewport(
        south: Double,
        west: Double,
        north: Double,
        east: Double,
        maxCount: Int = 350
    ): List<TransitStop> {
        ensureLoaded()
        val grid = spatialGrid ?: return emptyList()

        val minLatCell = floor(south * GRID_SCALE).toInt()
        val maxLatCell = floor(north * GRID_SCALE).toInt()
        val minLonCell = floor(west * GRID_SCALE).toInt()
        val maxLonCell = floor(east * GRID_SCALE).toInt()

        // Guard against excessively zoomed-out viewports
        if ((maxLatCell - minLatCell + 1) * (maxLonCell - minLonCell + 1) > 400) {
            return emptyList()
        }

        val matches = ArrayList<TransitStop>(256)
        for (latCell in minLatCell..maxLatCell) {
            for (lonCell in minLonCell..maxLonCell) {
                val bucket = grid[packCell(latCell, lonCell)] ?: continue
                for (stop in bucket) {
                    if (stop.latitude in south..north && stop.longitude in west..east) {
                        matches.add(stop)
                    }
                }
            }
        }

        if (matches.size <= maxCount) return matches

        val centerLat = (south + north) / 2.0
        val centerLon = (west + east) / 2.0
        return matches.sortedWith(
            compareBy<TransitStop> { priorityRank(it.type) }
                .thenBy {
                    val dLat = it.latitude - centerLat
                    val dLon = it.longitude - centerLon
                    dLat * dLat + dLon * dLon
                }
        ).take(maxCount)
    }

    suspend fun searchStops(
        query: String,
        biasLat: Double? = null,
        biasLon: Double? = null,
        limit: Int = 6
    ): List<SearchPlace> {
        val normQuery = normalizeForSearch(query)
        if (normQuery.length < 2) return emptyList()
        ensureLoaded()
        val items = allStops ?: return emptyList()

        val scored = ArrayList<Pair<Double, IndexedStop>>(32)
        for (item in items) {
            val idx = item.normalizedName.indexOf(normQuery)
            if (idx < 0) continue

            // Lower score = better match (prefix beats substring; closer beats far)
            var score = when {
                item.normalizedName == normQuery -> 0.0
                idx == 0 -> 10.0
                item.normalizedName[idx - 1] == ' ' -> 20.0
                else -> 40.0 + idx
            }
            score += priorityRank(item.stop.type) * 2.0
            if (biasLat != null && biasLon != null) {
                val distKm = GeoMath.distanceMeters(
                    biasLat,
                    biasLon,
                    item.stop.latitude,
                    item.stop.longitude
                ) / 1000.0
                score += distKm.coerceAtMost(300.0) * 0.15
            }
            scored.add(score to item)
        }

        return scored
            .sortedBy { it.first }
            .take(limit)
            .map { (_, item) ->
                val linePreview = item.stop.routes
                    .map { it.line }
                    .distinct()
                    .take(5)
                    .joinToString(", ")
                val subtitle = if (linePreview.isNotEmpty()) {
                    "${item.stop.type.displayLabel} • $linePreview"
                } else {
                    item.stop.type.displayLabel
                }
                SearchPlace(
                    name = item.stop.name,
                    subtitle = subtitle,
                    latitude = item.stop.latitude,
                    longitude = item.stop.longitude,
                    routes = item.stop.routes
                )
            }
    }

    private fun parseTsv(input: InputStream): List<IndexedStop> {
        val result = ArrayList<IndexedStop>(45_000)
        var idCounter = 1L
        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            var line = reader.readLine()
            while (line != null) {
                val t1 = line.indexOf('\t')
                val t2 = if (t1 >= 0) line.indexOf('\t', t1 + 1) else -1
                val t3 = if (t2 >= 0) line.indexOf('\t', t2 + 1) else -1
                if (t1 > 0 && t2 > t1 && t3 > t2 && t3 + 1 < line.length) {
                    val t4 = line.indexOf('\t', t3 + 1)
                    val t5 = if (t4 > t3) line.indexOf('\t', t4 + 1) else -1
                    val lat = line.substring(0, t1).toDoubleOrNull()
                    val lon = line.substring(t1 + 1, t2).toDoubleOrNull()
                    val type = parseTypeCode(line.substring(t2 + 1, t3))
                    val name = if (t4 > t3) line.substring(t3 + 1, t4) else line.substring(t3 + 1)
                    val routesRaw = when {
                        t4 > t3 && t5 > t4 -> line.substring(t4 + 1, t5)
                        t4 > t3 && t4 + 1 < line.length -> line.substring(t4 + 1)
                        else -> ""
                    }
                    val colorRaw = if (t5 > t4 && t5 + 1 < line.length) line.substring(t5 + 1).trim() else ""
                    if (lat != null && lon != null && type != null && name.isNotBlank()) {
                        result.add(
                            IndexedStop(
                                stop = TransitStop(
                                    id = idCounter++,
                                    name = name,
                                    type = type,
                                    latitude = lat,
                                    longitude = lon,
                                    routes = parseRoutes(routesRaw),
                                    colorHex = colorRaw.ifBlank { type.hexColor }
                                ),
                                normalizedName = normalizeForSearch(name)
                            )
                        )
                    }
                }
                line = reader.readLine()
            }
        }
        return result
    }

    private fun parseRoutes(raw: String): List<StopRoute> {
        if (raw.isBlank()) return emptyList()
        val parts = raw.split('|')
        val out = ArrayList<StopRoute>(parts.size)
        for (part in parts) {
            if (part.isBlank()) continue
            val sep = part.indexOf('>')
            if (sep > 0) {
                out.add(StopRoute(line = part.substring(0, sep), destination = part.substring(sep + 1)))
            } else {
                out.add(StopRoute(line = part))
            }
        }
        return out
    }

    companion object {
        private const val TAG = "HungaryTransitRepo"
        const val ASSET_NAME = "hu_transit_stops.bin"
        const val LINES_ASSET_NAME = "hu_transit_lines.bin"
        const val BORDER_MASK_ASSET_NAME = "hu_border_mask.bin"
        private const val GRID_SCALE = 20.0 // 0.05 degree cells (~5.5 km)

        private fun cellKey(lat: Double, lon: Double): Long {
            return packCell(floor(lat * GRID_SCALE).toInt(), floor(lon * GRID_SCALE).toInt())
        }

        private fun packCell(latCell: Int, lonCell: Int): Long {
            return (latCell.toLong() shl 32) or (lonCell.toLong() and 0xffffffffL)
        }

        private fun parseTypeCode(code: String): TransitStopType? = when (code) {
            "M" -> TransitStopType.METRO
            "H" -> TransitStopType.HEV
            "T" -> TransitStopType.TRAM
            "R" -> TransitStopType.RAIL
            "O" -> TransitStopType.TROLLEY
            "B" -> TransitStopType.BUS
            else -> null
        }

        private fun priorityRank(type: TransitStopType): Int = when (type) {
            TransitStopType.METRO -> 0
            TransitStopType.HEV -> 1
            TransitStopType.RAIL -> 2
            TransitStopType.TRAM -> 3
            TransitStopType.TROLLEY -> 4
            TransitStopType.BUS -> 5
        }

        internal fun normalizeForSearch(input: String): String {
            val decomposed = Normalizer.normalize(input.trim().lowercase(), Normalizer.Form.NFD)
            val sb = StringBuilder(decomposed.length)
            for (ch in decomposed) {
                if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }
    }
}
