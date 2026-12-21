package com.stopalert.app.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GitHubUpdateCheckerTest {

    @Test
    fun parsesNewerReleaseWithApkAsset() {
        val sample = """
            {
              "tag_name": "v1.2.0",
              "html_url": "https://github.com/example/stop-alert/releases/tag/v1.2.0",
              "body": "Added offline tile caching.",
              "assets": [
                {
                  "name": "stop-alert-v1.2.0.apk",
                  "browser_download_url": "https://github.com/example/stop-alert/releases/download/v1.2.0/stop-alert-v1.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val checker = GitHubUpdateChecker("example", "stop-alert", "1.0.0-debug")
        val update = checker.parseReleaseIfNewer(sample)

        assertNotNull(update)
        assertEquals("v1.2.0", update!!.tagName)
        assertEquals(
            "https://github.com/example/stop-alert/releases/download/v1.2.0/stop-alert-v1.2.0.apk",
            update.apkDownloadUrl
        )
    }

    @Test
    fun prefersReleaseApkOverDebugApkListedFirst() {
        val sample = """
            {
              "tag_name": "v1.0.4",
              "html_url": "https://github.com/example/stop-alert/releases/tag/v1.0.4",
              "body": "Bug fixes.",
              "assets": [
                {
                  "name": "stop-alert-v1.0.4-debug.apk",
                  "browser_download_url": "https://example.com/stop-alert-v1.0.4-debug.apk"
                },
                {
                  "name": "stop-alert-v1.0.4.debug.apk",
                  "browser_download_url": "https://example.com/stop-alert-v1.0.4.debug.apk"
                },
                {
                  "name": "stop-alert-v1.0.4.apk",
                  "browser_download_url": "https://example.com/stop-alert-v1.0.4.apk"
                }
              ]
            }
        """.trimIndent()

        val checker = GitHubUpdateChecker("example", "stop-alert", "1.0.3")
        val update = checker.parseReleaseIfNewer(sample)

        assertNotNull(update)
        assertEquals("https://example.com/stop-alert-v1.0.4.apk", update!!.apkDownloadUrl)
    }

    @Test
    fun returnsNullWhenAlreadyUpToDate() {
        val sample = """
            {
              "tag_name": "v1.0.0",
              "html_url": "https://github.com/example/stop-alert/releases/tag/v1.0.0",
              "assets": []
            }
        """.trimIndent()

        val checker = GitHubUpdateChecker("example", "stop-alert", "1.0.0")
        assertNull(checker.parseReleaseIfNewer(sample))
    }
}
