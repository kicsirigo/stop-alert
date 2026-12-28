package com.stopalert.app

import com.stopalert.app.data.local.HungaryTransitRepository
import com.stopalert.app.data.network.HungaryTransitStopsApi
import com.stopalert.app.domain.CoordinateParser
import com.stopalert.app.ui.theme.EnglishStrings
import com.stopalert.app.ui.theme.HungarianStrings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale

class StopAlertRegressionTest {

    @Test
    fun bundledHungaryStopsAsset_notGzExtension_andLoadsRealData() = runTest {
        // Regression guard: Android aapt2 strips .gz extensions in assets/, causing FileNotFoundException
        assertFalse(
            "Asset name must not end with .gz because aapt2 decompresses and renames it",
            HungaryTransitRepository.ASSET_NAME.endsWith(".gz", ignoreCase = true)
        )

        val assetFile = listOf(
            File("src/main/assets/${HungaryTransitRepository.ASSET_NAME}"),
            File("app/src/main/assets/${HungaryTransitRepository.ASSET_NAME}")
        ).firstOrNull { it.exists() }

        assertNotNull("Expected bundled asset ${HungaryTransitRepository.ASSET_NAME} to exist", assetFile)

        val repo = HungaryTransitRepository(openAssetStream = { FileInputStream(assetFile!!) })

        // Budapest viewport
        val bpStops = repo.getStopsInViewport(47.48, 19.04, 47.51, 19.09, maxCount = 500)
        assertTrue("Expected dense Budapest stops, found ${bpStops.size}", bpStops.size >= 50)
        assertTrue(
            "All returned stops must be inside Hungary bbox",
            bpStops.all { HungaryTransitStopsApi.isInsideHungary(it.latitude, it.longitude) }
        )

        // Rural Hungary coverage checks (Őriszentpéter, Kiskunfélegyháza, Szeged, Debrecen)
        val oriszentpeter = repo.searchStops("oriszentpeter")
        assertTrue("Expected rural stop match for Őriszentpéter", oriszentpeter.isNotEmpty())

        val felegyhaza = repo.searchStops("kiskunfelegyhaza")
        assertTrue("Expected rural stop match for Kiskunfélegyháza", felegyhaza.isNotEmpty())

        val kalvin = repo.searchStops("kalvin")
        assertTrue("Expected Budapest stop match for Kálvin", kalvin.isNotEmpty())

        // Chaotic hub check: Újpest-központ stops should have line numbers + directions attached
        val ujpest = repo.searchStops("ujpest-kozpont", limit = 15)
        assertTrue(
            "Expected Újpest-központ stops to include route lines/directions",
            ujpest.any { it.routes.isNotEmpty() }
        )

        // Merged rail station check: Keleti pályaudvar viewport should have <= 2 rail markers (not 10+ platforms)
        val keletiRail = repo.getStopsInViewport(47.498, 19.080, 47.503, 19.088)
            .filter { it.type == com.stopalert.app.data.network.TransitStopType.RAIL }
        assertTrue("Expected merged Keleti rail station (<= 2), found ${keletiRail.size}", keletiRail.size <= 2)

        // Merged Metro & official colors check
        val deakMetro = repo.getStopsInViewport(47.495, 19.051, 47.501, 19.059)
            .filter { it.type == com.stopalert.app.data.network.TransitStopType.METRO }
        assertTrue("Expected Deák Ferenc tér Metro to be merged (<= 2), found ${deakMetro.size}", deakMetro.size in 1..2)
        assertTrue(
            "Expected official Metro hex color on Metro stop",
            deakMetro.all { it.colorHex in setOf("#FFD800", "#E41F18", "#005CA5", "#4CA22F") }
        )

        // Metro/HÉV lines GeoJSON asset check
        val linesFile = listOf(
            File("src/main/assets/${HungaryTransitRepository.LINES_ASSET_NAME}"),
            File("app/src/main/assets/${HungaryTransitRepository.LINES_ASSET_NAME}")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected ${HungaryTransitRepository.LINES_ASSET_NAME} to exist", linesFile)

        val repoWithLines = HungaryTransitRepository(
            openAssetStream = { FileInputStream(assetFile!!) },
            openLinesStream = { FileInputStream(linesFile!!) }
        )
        val linesJson = repoWithLines.loadTransitLinesGeoJson()
        assertNotNull("Expected Metro/HÉV lines GeoJSON to load", linesJson)
        for (line in listOf("M1", "M2", "M3", "M4", "H5", "H6", "H7", "H8")) {
            assertTrue("Expected line $line in hu_transit_lines.bin", linesJson!!.contains("\"line\":\"$line\""))
        }

        // Hungary border mask GeoJSON asset check
        val maskFile = listOf(
            File("src/main/assets/${HungaryTransitRepository.BORDER_MASK_ASSET_NAME}"),
            File("app/src/main/assets/${HungaryTransitRepository.BORDER_MASK_ASSET_NAME}")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected ${HungaryTransitRepository.BORDER_MASK_ASSET_NAME} to exist", maskFile)

        val repoWithMask = HungaryTransitRepository(
            openAssetStream = { FileInputStream(assetFile!!) },
            openBorderMaskStream = { FileInputStream(maskFile!!) }
        )
        val maskJson = repoWithMask.loadHungaryMaskGeoJson()
        assertNotNull("Expected Hungary border mask GeoJSON to load", maskJson)
        assertTrue("Expected inverted mask feature", maskJson!!.contains("\"role\":\"mask\""))
        assertTrue("Expected border outline feature", maskJson.contains("\"role\":\"border\""))
    }

    @Test
    fun hungarianLocale_doesNotBreakDecimalDotsInQueriesOrCoords() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("hu-HU"))
            val query = HungaryTransitStopsApi.buildOverpassQuery(47.49, 19.04, 47.51, 19.06)
            assertTrue("Query must use decimal dots under hu_HU locale: $query", query.contains("47.4900,19.0400,47.5100,19.0600"))
            assertFalse("Query must not contain Hungarian decimal comma: $query", query.contains("47,4900"))

            val parsed = CoordinateParser.parseLatLon("47.4979, 19.0402")
            assertNotNull(parsed)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun englishAndHungarianStrings_haveNoBlankLabels() {
        val en = EnglishStrings
        val hu = HungarianStrings

        val samples = listOf(
            en.searchPlaceholder, hu.searchPlaceholder,
            en.armAlarm, hu.armAlarm,
            en.stopTracking, hu.stopTracking,
            en.setPinHere, hu.setPinHere,
            en.settingsTitle, hu.settingsTitle,
            en.languageTitle, hu.languageTitle,
            en.stopAlarm, hu.stopAlarm,
            en.modeCar, hu.modeCar,
            en.modeTrain, hu.modeTrain,
            en.modeBus, hu.modeBus,
            en.modeTram, hu.modeTram,
            en.modeWalk, hu.modeWalk
        )
        assertTrue("All UI strings must be non-blank", samples.all { it.isNotBlank() })
    }
}
