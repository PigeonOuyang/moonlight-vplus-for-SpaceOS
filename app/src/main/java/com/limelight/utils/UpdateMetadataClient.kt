package com.limelight.utils

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal data class UpdateMetadata(
    val source: String,
    val version: String,
    val releaseNotes: String?,
    val releasePageUrl: String,
    val apkName: String?,
    val downloadUrls: List<String>,
    val expectedSha256: String?,
    val expectedSize: Long?
)

internal object UpdateMetadataClient {
    private const val TAG = "UpdateMetadataClient"
    private const val FORK_REPO = "PigeonOuyang/moonlight-vplus-for-SpaceOS"
    // The fork mirrors upstream's pre-release status, so the newest release may be a pre-release.
    private const val GITHUB_API_URL = "https://api.github.com/repos/$FORK_REPO/releases?per_page=10"
    internal const val GITHUB_RELEASE_PAGE_URL = "https://github.com/$FORK_REPO/releases"
    private const val GITHUB_RELEASE_TAG_BASE_URL = "https://github.com/$FORK_REPO/releases/tag"

    // The release publishes two APKs under the same version tag:
    // - original spaceos build: no variant in the file name
    // - window-streaming build: file name contains "-window-streaming"
    // A feature-only marker class lets both branches share the same code and merge cleanly.
    private val releaseAssetVariant: String by lazy {
        if (runCatching { Class.forName("com.limelight.spatial.WindowStreamBuildMarker") }.isSuccess) {
            "window-streaming"
        } else {
            ""
        }
    }

    private const val CONNECT_TIMEOUT_MS = 2_000L
    private const val READ_TIMEOUT_MS = 5_000L
    private const val CALL_TIMEOUT_MS = 7_000L
    private const val MAX_METADATA_BYTES = 4 * 1024 * 1024L

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun fetchForChinese(): UpdateMetadata? = fetchGithubRelease()

    fun fetchForGithub(): UpdateMetadata? = fetchGithubRelease()

    private fun fetchGithubRelease(): UpdateMetadata? {
        val json = executeText("github", GITHUB_API_URL) ?: return null
        val releases = runCatching { JSONArray(json) }.getOrNull() ?: return null
        val response = (0 until releases.length())
            .mapNotNull { releases.optJSONObject(it) }
            .firstOrNull { !it.optBoolean("draft", false) }
            ?: return null
        val version = response.optString("tag_name")
            .replaceFirst("^[Vv]".toRegex(), "")
            .takeIf { it.isNotBlank() }
            ?: return null
        val releaseNotes = response.optString("body")
        val releasePageUrl = response.optString("html_url").takeIf { it.isNotBlank() }
            ?: "$GITHUB_RELEASE_TAG_BASE_URL/v$version"

        val apkAssets = response.optJSONArray("assets")?.let { assets ->
            (0 until assets.length())
                .mapNotNull { assets.optJSONObject(it) }
                .filter { asset ->
                    asset.optString("name").endsWith(".apk", ignoreCase = true) &&
                        asset.optString("browser_download_url").startsWith("https://")
                }
        }.orEmpty()
        val nonRootAssets = apkAssets.filterNot { it.optString("name").contains("root", ignoreCase = true) }
        val candidateAssets = nonRootAssets.ifEmpty { apkAssets }
        val variant = releaseAssetVariant
        val preferredAssets = if (variant.isEmpty()) {
            candidateAssets.filterNot { it.optString("name").contains("window-streaming", ignoreCase = true) }
        } else {
            candidateAssets.filter { it.optString("name").contains(variant, ignoreCase = true) }
        }
        val asset = preferredAssets.firstOrNull() ?: candidateAssets.firstOrNull()

        val apkUrl = asset?.optString("browser_download_url")?.takeIf { it.isNotBlank() }
        val apkName = asset?.optString("name")?.takeIf { it.isNotBlank() }
        val digest = asset?.optString("digest")
            ?.removePrefix("sha256:")
            ?.lowercase()
            ?.takeIf { it.matches(SHA256_PATTERN) }
        val sha256 = digest ?: extractSha256ForApk(releaseNotes, apkName)
        val size = asset?.optLong("size", -1L)?.takeIf { it > 0L }
        return UpdateMetadata(
            source = "github",
            version = version,
            releaseNotes = releaseNotes.takeIf { it.isNotBlank() },
            releasePageUrl = releasePageUrl,
            apkName = apkName,
            downloadUrls = listOfNotNull(apkUrl),
            expectedSha256 = sha256,
            expectedSize = size
        )
    }

    private fun executeText(source: String, url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Moonlight-Android")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val body = response.body ?: return null
                if (!response.isSuccessful) return null
                readBodyWithinLimit(body)
            }
        } catch (e: IOException) {
            Log.w(TAG, "$source request failed: ${e.message}")
            null
        }
    }

    private fun readBodyWithinLimit(body: ResponseBody): String? {
        if (body.contentLength() > MAX_METADATA_BYTES) return null

        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                total += count
                if (total > MAX_METADATA_BYTES) return null
                output.write(buffer, 0, count)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun extractSha256ForApk(notes: String, apkName: String?): String? {
        if (apkName.isNullOrBlank()) return null
        val name = Regex.escape(apkName)
        val patterns = listOf(
            Regex("([a-fA-F0-9]{64})\\s+\\*?$name", RegexOption.IGNORE_CASE),
            Regex("$name\\s*[:=\\-]?\\s*([a-fA-F0-9]{64})", RegexOption.IGNORE_CASE)
        )
        return patterns.firstNotNullOfOrNull { pattern ->
            pattern.find(notes)?.groupValues?.getOrNull(1)?.lowercase()
        }
    }

    private val SHA256_PATTERN = Regex("[a-f0-9]{64}")
}
