package com.stopalert.app.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {

    @Test
    fun comparesStandardAndPrefixedVersions() {
        assertTrue(SemVer.isNewer("v1.2.0", "1.1.9"))
        assertTrue(SemVer.isNewer("2.0.0", "v1.9.9"))
        assertFalse(SemVer.isNewer("v1.0.0", "1.0.0"))
        assertFalse(SemVer.isNewer("v0.9.9", "1.0.0"))
    }

    @Test
    fun releaseBeatsPreRelease() {
        assertTrue(SemVer.isNewer("v1.0.0", "1.0.0-beta.1"))
        assertFalse(SemVer.isNewer("v1.0.0-alpha.1", "1.0.0"))
    }
}
