package app.rho.core.protocol.update

import app.rho.core.model.APP_RELEASES_PAGE_URL
import app.rho.core.model.AppReleaseInfo
import app.rho.core.model.AppUpdateCheckResult
import app.rho.core.model.AppVersion
import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.long
import app.rho.core.model.str
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Lightweight GitHub Releases REST API client for checking stable app updates without
 * requiring authentication tokens on public repositories.
 */
class GitHubReleaseClient(
    private val httpClient: OkHttpClient,
    private val repoOwner: String = DEFAULT_REPO_OWNER,
    private val repoName: String = DEFAULT_REPO_NAME,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val json: Json = CoreJson.Default,
) {
    private class ReleaseCheckException(message: String) : IOException(message)

    suspend fun checkLatestRelease(
        currentVersion: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<AppUpdateCheckResult> = withContext(Dispatchers.IO) {
        val url = "${apiBaseUrl.trimEnd('/')}/repos/$repoOwner/$repoName/releases/latest"
        val userAgent = "Rho/${currentVersion.trim().ifEmpty { "0.0.0" }}"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", GITHUB_API_VERSION)
            .header("User-Agent", userAgent)
            .build()

        val call = httpClient.newCall(request)
        val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
        }
        try {
            call.execute().use { resp ->
                val rawBody = resp.body.string()
                when {
                    resp.code == 404 -> throw ReleaseCheckException(
                        "未找到已发布的正式版本（仓库可能尚未发布 Release 或为私有仓库）"
                    )
                    (resp.code == 403 || resp.code == 429) && isRateLimited(resp.header("X-RateLimit-Remaining"), rawBody) ->
                        throw ReleaseCheckException("GitHub API 请求次数已达上限，请稍后再试")
                    !resp.isSuccessful -> throw ReleaseCheckException(
                        "检查更新失败（HTTP ${resp.code}）"
                    )
                }

                val release = parseReleaseJson(rawBody)
                    ?: throw ReleaseCheckException("无法解析 GitHub Release 响应数据")
                if (release.isPrerelease) {
                    throw ReleaseCheckException("当前最新 Release 为预发布版本，已忽略")
                }

                Result.success(
                    AppUpdateCheckResult(
                        currentVersion = currentVersion,
                        latestRelease = release,
                        hasUpdate = release.isNewerThan(currentVersion),
                        checkedAt = nowMs,
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ReleaseCheckException) {
            Result.failure(e)
        } catch (_: UnknownHostException) {
            Result.failure(IOException("无法连接 GitHub，请检查网络设置"))
        } catch (_: SocketTimeoutException) {
            Result.failure(IOException("连接 GitHub 超时，请稍后重试"))
        } catch (e: IOException) {
            Result.failure(IOException("网络请求失败：${e.message ?: "请检查网络连接"}"))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            cancelHandle.dispose()
        }
    }

    internal fun parseReleaseJson(raw: String): AppReleaseInfo? {
        val root = CoreJson.parseObjectOrNull(raw, json) ?: return null
        if (root.bool("draft") == true) return null

        val tagName = root.str("tag_name")?.trim().orEmpty()
        if (tagName.isEmpty()) return null
        val normalizedVersion = tagName.removePrefix("v").removePrefix("V").trim()
        val parsedVersion = AppVersion.parse(normalizedVersion) ?: return null

        val isPrerelease = (root.bool("prerelease") == true) || parsedVersion.isPrerelease
        val title = root.str("name")?.trim().orEmpty().ifEmpty { "Rho $tagName" }
        val body = root.str("body")?.trim().orEmpty()
        val htmlUrl = root.str("html_url")?.trim().orEmpty()
            .ifEmpty { "https://github.com/$repoOwner/$repoName/releases/tag/$tagName" }
        val publishedAt = root.str("published_at")?.trim()?.takeIf { it.isNotEmpty() }

        val apkAsset = selectApkAsset(root.asArrayOrNull("assets"))

        return AppReleaseInfo(
            tagName = tagName,
            versionName = normalizedVersion,
            title = title,
            body = body,
            htmlUrl = htmlUrl,
            apkDownloadUrl = apkAsset?.downloadUrl,
            apkAssetName = apkAsset?.name,
            apkSizeBytes = apkAsset?.sizeBytes,
            publishedAt = publishedAt,
            isPrerelease = isPrerelease,
        )
    }

    private data class ApkAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long?,
    )

    private fun selectApkAsset(assets: kotlinx.serialization.json.JsonArray?): ApkAsset? {
        if (assets == null) return null
        val candidates = assets.mapNotNull { elem ->
            val obj = elem.asObjectOrNull() ?: return@mapNotNull null
            val name = obj.str("name")?.trim().orEmpty()
            val url = obj.str("browser_download_url")?.trim().orEmpty()
            if (!name.endsWith(".apk", ignoreCase = true)) return@mapNotNull null
            if (!url.startsWith("https://") && !url.startsWith("http://")) return@mapNotNull null
            ApkAsset(
                name = name,
                downloadUrl = url,
                sizeBytes = obj.long("size")?.takeIf { it > 0L },
            )
        }
        return candidates.firstOrNull { it.name.startsWith("Rho-", ignoreCase = true) }
            ?: candidates.firstOrNull()
    }

    private fun isRateLimited(remainingHeader: String?, rawBody: String): Boolean {
        if (remainingHeader?.trim() == "0") return true
        return rawBody.contains("rate limit", ignoreCase = true)
    }

    companion object {
        const val DEFAULT_REPO_OWNER = "pupa880"
        const val DEFAULT_REPO_NAME = "Rho"
        const val DEFAULT_API_BASE_URL = "https://api.github.com"
        const val GITHUB_API_VERSION = "2022-11-28"
        const val DEFAULT_AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
        const val RELEASES_PAGE_URL = APP_RELEASES_PAGE_URL
    }
}
