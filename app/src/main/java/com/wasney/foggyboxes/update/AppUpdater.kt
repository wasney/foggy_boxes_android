package com.wasney.foggyboxes.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.wasney.foggyboxes.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val body: String,
    val isPrerelease: Boolean,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkAssetName: String?
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class NoReleasesYet(val repoUrl: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object AppUpdater {

    val repoHtmlUrl: String
        get() = "https://github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}"

    private val releasesApiUrl: String
        get() = "https://api.github.com/repos/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}/releases?per_page=20"

    suspend fun checkForUpdates(includePrereleases: Boolean): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            try {
                val connection = (URL(releasesApiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "FoggyBoxes-Android/${BuildConfig.VERSION_NAME}")
                }

                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@withContext UpdateCheckResult.NoReleasesYet(repoHtmlUrl)
                }
                if (code !in 200..299) {
                    return@withContext UpdateCheckResult.Error("GitHub returned HTTP $code")
                }

                val responseText = BufferedReader(InputStreamReader(connection.inputStream)).use {
                    it.readText()
                }
                val releases = JSONArray(responseText)
                val candidate = findBestCandidate(releases, includePrereleases)
                    ?: return@withContext UpdateCheckResult.NoReleasesYet(repoHtmlUrl)

                val currentVersion = BuildConfig.VERSION_NAME
                if (isNewerVersion(candidate.tagName, currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(candidate)
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            } catch (e: Exception) {
                UpdateCheckResult.Error(e.message ?: "Unable to reach GitHub")
            }
        }

    fun openReleaseOnGitHub(context: Context, release: ReleaseInfo, preferDirectApk: Boolean = false) {
        val targetUrl = if (preferDirectApk && !release.apkDownloadUrl.isNullOrBlank()) {
            release.apkDownloadUrl
        } else {
            release.htmlUrl
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openRepository(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(repoHtmlUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun findBestCandidate(releases: JSONArray, includePrereleases: Boolean): ReleaseInfo? {
        for (i in 0 until releases.length()) {
            val obj = releases.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val isPre = obj.optBoolean("prerelease", false)
            if (isPre && !includePrereleases) continue

            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) continue
            val name = obj.optString("name", tag).ifBlank { tag }
            val body = obj.optString("body", "").trim()
            val htmlUrl = obj.optString("html_url", "$repoHtmlUrl/releases")
            val (apkUrl, apkName) = extractApkAsset(obj)

            return ReleaseInfo(
                tagName = tag,
                title = name,
                body = body,
                isPrerelease = isPre,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
                apkAssetName = apkName
            )
        }
        return null
    }

    private fun extractApkAsset(releaseJson: JSONObject): Pair<String?, String?> {
        val assets = releaseJson.optJSONArray("assets") ?: return null to null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                val url = asset.optString("browser_download_url", "")
                if (url.isNotBlank()) {
                    return url to name
                }
            }
        }
        return null to null
    }

    /**
     * Compares semantic versions like "v1.0.1", "1.1.0-beta.1", "v1.1.0".
     * Returns true if [remoteTag] is strictly newer than [localVersion].
     */
    internal fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val remote = parseSemVer(remoteTag)
        val local = parseSemVer(localVersion)

        val maxCore = maxOf(remote.core.size, local.core.size)
        for (i in 0 until maxCore) {
            val r = remote.core.getOrElse(i) { 0 }
            val l = local.core.getOrElse(i) { 0 }
            if (r != l) return r > l
        }

        // Same numeric core: stable release > prerelease
        if (remote.prerelease == null && local.prerelease != null) return true
        if (remote.prerelease != null && local.prerelease == null) return false
        if (remote.prerelease == null && local.prerelease == null) return false

        return comparePrerelease(remote.prerelease!!, local.prerelease!!) > 0
    }

    private data class SemVer(val core: List<Int>, val prerelease: String?)

    private fun parseSemVer(raw: String): SemVer {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val dashIndex = cleaned.indexOf('-')
        val corePart = if (dashIndex >= 0) cleaned.substring(0, dashIndex) else cleaned
        val prePart = if (dashIndex >= 0) cleaned.substring(dashIndex + 1).ifBlank { null } else null
        val coreNums = corePart.split('.').map { it.toIntOrNull() ?: 0 }
        return SemVer(coreNums, prePart)
    }

    private fun comparePrerelease(a: String, b: String): Int {
        val partsA = a.split('.', '-')
        val partsB = b.split('.', '-')
        val len = maxOf(partsA.size, partsB.size)
        for (i in 0 until len) {
            val pa = partsA.getOrNull(i) ?: return -1
            val pb = partsB.getOrNull(i) ?: return 1
            val na = pa.toIntOrNull()
            val nb = pb.toIntOrNull()
            val cmp = when {
                na != null && nb != null -> na.compareTo(nb)
                else -> pa.compareTo(pb, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}
