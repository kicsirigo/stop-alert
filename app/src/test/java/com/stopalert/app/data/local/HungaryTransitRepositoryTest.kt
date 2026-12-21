package com.stopalert.app.data.local

import com.stopalert.app.data.network.TransitStopType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class HungaryTransitRepositoryTest {

    private fun gzipBytes(tsv: String): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(tsv.toByteArray(Charsets.UTF_8)) }
        return baos.toByteArray()
    }

    private val sampleTsv = """
        47.48970	19.06160	M	Kálvin tér M	M3>Újpest-központ|M4>Kelenföld vasútállomás
        47.50050	19.08300	R	Keleti pályaudvar	S60>Sülysáp|S80>Gödöllő
        46.84010	16.42250	R	Őriszentpéter
        46.71200	19.84500	B	Kiskunfélegyháza, autóbusz-állomás	5215>Kecskemét
    """.trimIndent() + "\n"

    @Test
    fun queriesStopsInsideViewportInstantly() = runTest {
        val bytes = gzipBytes(sampleTsv)
        val repo = HungaryTransitRepository(openAssetStream = { ByteArrayInputStream(bytes) })

        val budapest = repo.getStopsInViewport(47.45, 19.00, 47.55, 19.15)
        assertEquals(2, budapest.size)
        val kalvin = budapest.first { it.name == "Kálvin tér M" }
        assertEquals(TransitStopType.METRO, kalvin.type)
        assertEquals(2, kalvin.routes.size)
        assertEquals("M3", kalvin.routes[0].line)
        assertEquals("Újpest-központ", kalvin.routes[0].destination)

        val rural = repo.getStopsInViewport(46.80, 16.38, 46.88, 16.48)
        assertEquals(1, rural.size)
        assertEquals("Őriszentpéter", rural[0].name)
        assertTrue(rural[0].routes.isEmpty())
    }

    @Test
    fun accentInsensitiveHungarianSearchWorksOffline() = runTest {
        val bytes = gzipBytes(sampleTsv)
        val repo = HungaryTransitRepository(openAssetStream = { ByteArrayInputStream(bytes) })

        val res1 = repo.searchStops("kalvin")
        assertEquals(1, res1.size)
        assertEquals("Kálvin tér M", res1[0].name)

        val res2 = repo.searchStops("oriszentpeter")
        assertEquals(1, res2.size)
        assertEquals("Őriszentpéter", res2[0].name)

        val res3 = repo.searchStops("kiskunfelegyhaza")
        assertEquals(1, res3.size)
        assertEquals("Kiskunfélegyháza, autóbusz-állomás", res3[0].name)
    }
}
