package com.stopalert.app.data.network

import com.stopalert.app.domain.SemVer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ReleaseUpdate(
    val tagName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?
)

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String,
    @SerialName("html_url") val htmlUrl: String,
    val body: String? = null,
    val assets: List<GitHubAssetDto> = emptyList()
)

@Serializable
internal data class GitHubAssetDto(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String
)

class GitHubUpdateChecker(
    private val owner: String,
    private val repo: String,
    private val currentVersionName: String,
    private val client: OkHttpClient = defaultClient()
) {
    private val json = Json { ignoreUnknownKeys = true }

    val isConfigured: Boolean
        get() = owner.isNotBlank() &&
            repo.isNotBlank() &&
            owner != "your-github-username"

    suspend fun checkForUpdate(): Result<ReleaseUpdate?> = withContext(Dispatchers.IO) {
        if (!isConfigured) return@withContext Result.success(null)

        runCatching {
            val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "StopAlert/$currentVersionName (Android)")
                .build()

            client.newCall(request).execute().use { response ->
                if (response.code == 404) return@use null
                if (!response.isSuccessful) {
                    error("GitHub release check failed with HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                parseReleaseIfNewer(body)
            }
        }
    }

    internal fun parseReleaseIfNewer(jsonString: String): ReleaseUpdate? {
        if (jsonString.isBlank()) return null
        val dto = json.decodeFromString<GitHubReleaseDto>(jsonString)
        val cleanCurrent = currentVersionName.trim().removePrefix("v").substringBefore("-debug")
        if (!SemVer.isNewer(dto.tagName, cleanCurrent)) return null

        val apkAsset = dto.assets.firstOrNull {
            it.name.endsWith(".apk", ignoreCase = true) &&
                !it.name.contains("-debug", ignoreCase = true)
        } ?: dto.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

        return ReleaseUpdate(
            tagName = dto.tagName,
            releaseNotes = dto.body.orEmpty().trim(),
            htmlUrl = dto.htmlUrl,
            apkDownloadUrl = apkAsset?.downloadUrl
        )
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
}
