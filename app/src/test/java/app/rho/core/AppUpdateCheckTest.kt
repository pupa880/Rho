package app.rho.core

import app.rho.core.data.RhoRepository
import app.rho.core.model.AppReleaseInfo
import app.rho.core.model.AppSettings
import app.rho.core.model.AppVersion
import app.rho.core.model.pendingUpdatePrompt
import app.rho.core.protocol.update.GitHubReleaseClient
import app.rho.ui.screens.formatByteSize
import app.rho.ui.screens.formatPublishedDate
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckTest {

    @Test
    fun semVerParsingAndComparison() {
        assertEquals(AppVersion(0, 3, 0), AppVersion.parse("0.3.0"))
        assertEquals(AppVersion(0, 3, 0), AppVersion.parse("v0.3.0"))
        assertEquals(AppVersion(1, 2, 0), AppVersion.parse("V1.2"))
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("v1.2.3+20261230"))
        assertEquals(AppVersion(0, 4, 0, listOf("beta", "1")), AppVersion.parse("v0.4.0-beta.1"))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("not-a-version"))
        assertNull(AppVersion.parse("v1.2.3-"))

        assertTrue(AppVersion.isNewer("v0.3.1", "0.3.0"))
        assertTrue(AppVersion.isNewer("v0.10.0", "0.3.0"))
        assertTrue(AppVersion.isNewer("v1.0.0", "0.9.9"))
        assertFalse(AppVersion.isNewer("v0.3.0", "0.3.0"))
        assertFalse(AppVersion.isNewer("v0.2.9", "0.3.0"))

        // Stable release beats pre-release of the same core version.
        assertTrue(AppVersion.isNewer("0.4.0", "0.4.0-beta.1"))
        assertFalse(AppVersion.isNewer("0.4.0-beta.1", "0.4.0"))
        // Numeric pre-release identifiers compare numerically.
        assertTrue(AppVersion.isNewer("0.4.0-beta.10", "0.4.0-beta.2"))
        assertTrue(AppVersion.isNewer("0.4.0-rc.1", "0.4.0-beta.9"))
    }

    @Test
    fun promptOnlyOffersUnseenStableVersionsWithAutomaticChecksEnabled() {
        val release = AppReleaseInfo("v0.5.0", "0.5.0", "Rho v0.5.0", htmlUrl = "")
        val settings = AppSettings(cachedLatestRelease = release)
        assertEquals(release, settings.pendingUpdatePrompt("0.4.0"))
        assertNull(settings.pendingUpdatePrompt("0.5.0"))
        assertNull(settings.copy(autoCheckUpdatesEnabled = false).pendingUpdatePrompt("0.4.0"))
        assertNull(settings.copy(cachedLatestRelease = release.copy(isPrerelease = true)).pendingUpdatePrompt("0.4.0"))
        assertNull(settings.copy(lastPromptedUpdateVersion = "0.5.0").pendingUpdatePrompt("0.4.0"))
        assertNull(settings.copy(lastPromptedUpdateVersion = "0.6.0").pendingUpdatePrompt("0.4.0"))
        assertEquals(release, settings.copy(lastPromptedUpdateVersion = "0.4.1").pendingUpdatePrompt("0.4.0"))
    }

    @Test
    fun fetchesLatestStableReleaseAndSelectsRhoApkAsset() = runTest {
        var capturedPath = ""
        var capturedAccept = ""
        var capturedUserAgent = ""

        val payload = """
            {
              "tag_name": "v0.4.0",
              "name": "Rho v0.4.0",
              "body": "## 本次更新\n\n- 新增检查更新功能",
              "html_url": "https://github.com/pupa880/Rho/releases/tag/v0.4.0",
              "published_at": "2026-12-30T08:00:00Z",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "other-debug.apk",
                  "size": 1024000,
                  "browser_download_url": "https://github.com/pupa880/Rho/releases/download/v0.4.0/other-debug.apk"
                },
                {
                  "name": "Rho-v0.4.0.apk",
                  "size": 15728640,
                  "browser_download_url": "https://github.com/pupa880/Rho/releases/download/v0.4.0/Rho-v0.4.0.apk"
                }
              ]
            }
        """.trimIndent()

        withLocalServer(
            handler = { exchange ->
                capturedPath = exchange.requestURI.path
                capturedAccept = exchange.requestHeaders.getFirst("Accept").orEmpty()
                capturedUserAgent = exchange.requestHeaders.getFirst("User-Agent").orEmpty()
                val bytes = payload.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            },
        ) { baseUrl ->
            val client = GitHubReleaseClient(
                httpClient = OkHttpClient(),
                apiBaseUrl = baseUrl,
            )
            val result = client.checkLatestRelease(currentVersion = "0.3.0", nowMs = 123456L)
                .getOrThrow()

            assertEquals("/repos/pupa880/Rho/releases/latest", capturedPath)
            assertEquals("application/vnd.github+json", capturedAccept)
            assertEquals("Rho/0.3.0", capturedUserAgent)

            assertTrue(result.hasUpdate)
            assertEquals(123456L, result.checkedAt)
            assertEquals("v0.4.0", result.latestRelease.tagName)
            assertEquals("0.4.0", result.latestRelease.versionName)
            assertEquals("Rho v0.4.0", result.latestRelease.title)
            assertTrue(result.latestRelease.body.contains("新增检查更新功能"))
            assertEquals("Rho-v0.4.0.apk", result.latestRelease.apkAssetName)
            assertEquals(15728640L, result.latestRelease.apkSizeBytes)
            assertEquals(
                "https://github.com/pupa880/Rho/releases/download/v0.4.0/Rho-v0.4.0.apk",
                result.latestRelease.apkDownloadUrl,
            )
        }
    }

    @Test
    fun reportsUpToDateAndHandlesHttpErrorStates() = runTest {
        withLocalServer(
            handler = { exchange ->
                when (exchange.requestURI.path) {
                    "/repos/owner/same/releases/latest" -> {
                        val bytes = """{"tag_name":"v0.3.0","name":"Rho v0.3.0","draft":false,"prerelease":false}""".toByteArray()
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                    "/repos/owner/prerelease/releases/latest" -> {
                        val bytes = """{"tag_name":"v0.4.0-beta.1","name":"Beta","draft":false,"prerelease":true}""".toByteArray()
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                    "/repos/owner/limited/releases/latest" -> {
                        exchange.responseHeaders.add("X-RateLimit-Remaining", "0")
                        val bytes = """{"message":"API rate limit exceeded"}""".toByteArray()
                        exchange.sendResponseHeaders(403, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                    else -> {
                        val bytes = """{"message":"Not Found"}""".toByteArray()
                        exchange.sendResponseHeaders(404, bytes.size.toLong())
                        exchange.responseBody.use { it.write(bytes) }
                    }
                }
            },
        ) { baseUrl ->
            val okHttp = OkHttpClient()

            val sameRes = GitHubReleaseClient(okHttp, "owner", "same", baseUrl)
                .checkLatestRelease("0.3.0")
                .getOrThrow()
            assertFalse(sameRes.hasUpdate)

            val preRes = GitHubReleaseClient(okHttp, "owner", "prerelease", baseUrl)
                .checkLatestRelease("0.3.0")
            assertTrue(preRes.isFailure)
            assertTrue(preRes.exceptionOrNull()?.message.orEmpty().contains("预发布"))

            val rateRes = GitHubReleaseClient(okHttp, "owner", "limited", baseUrl)
                .checkLatestRelease("0.3.0")
            assertTrue(rateRes.isFailure)
            assertTrue(rateRes.exceptionOrNull()?.message.orEmpty().contains("上限"))

            val notFoundRes = GitHubReleaseClient(okHttp, "owner", "missing", baseUrl)
                .checkLatestRelease("0.3.0")
            assertTrue(notFoundRes.isFailure)
            assertTrue(notFoundRes.exceptionOrNull()?.message.orEmpty().contains("未找到"))
        }
    }

    @Test
    fun repositoryPersistsUpdateCacheRespects24hCooldownAndStripsFromBackup() = runTest {
        val tempDir: File = Files.createTempDirectory("rho-update-repo-test").toFile()
        try {
            val payload = """
                {
                  "tag_name": "v0.4.0",
                  "name": "Rho v0.4.0",
                  "body": "- 改进体验",
                  "html_url": "https://github.com/pupa880/Rho/releases/tag/v0.4.0",
                  "published_at": "2026-12-30T08:00:00Z",
                  "draft": false,
                  "prerelease": false
                }
            """.trimIndent()

            withLocalServer(
                handler = { exchange ->
                    val bytes = payload.toByteArray()
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                },
            ) { baseUrl ->
                val client = GitHubReleaseClient(OkHttpClient(), apiBaseUrl = baseUrl)
                val repo = RhoRepository(dataDir = tempDir, releaseClient = client)

                val t0 = 1_700_000_000_000L
                assertTrue(repo.providerStore.shouldAutoCheckAppUpdate(nowMs = t0))
                assertNull(repo.providerStore.availableAppUpdate("0.3.0"))

                val check = repo.providerStore.checkAppUpdate(currentVersion = "0.3.0", nowMs = t0).getOrThrow()
                assertTrue(check.hasUpdate)
                assertNotNull(repo.providerStore.availableAppUpdate("0.3.0"))
                // Once installed app reaches 0.4.0, cached release is no longer reported as an update.
                assertNull(repo.providerStore.availableAppUpdate("0.4.0"))

                repo.providerStore.markUpdatePromptShown("0.3.1")
                assertNotNull(repo.settings.value.pendingUpdatePrompt("0.3.0"))
                repo.providerStore.markUpdatePromptShown("0.4.0")
                assertNull(repo.settings.value.pendingUpdatePrompt("0.3.0"))
                assertNotNull(repo.providerStore.availableAppUpdate("0.3.0"))
                assertTrue(repo.providerStore.checkAppUpdate(currentVersion = "0.3.0", nowMs = t0).getOrThrow().hasUpdate)
                assertNull(repo.settings.value.pendingUpdatePrompt("0.3.0"))

                // Within 24h -> throttled.
                assertFalse(repo.providerStore.shouldAutoCheckAppUpdate(nowMs = t0 + 12L * 60 * 60 * 1000))
                // After 24h -> eligible again.
                assertTrue(repo.providerStore.shouldAutoCheckAppUpdate(nowMs = t0 + GitHubReleaseClient.DEFAULT_AUTO_CHECK_INTERVAL_MS))

                // User disables auto check -> never auto checks even after 24h.
                repo.providerStore.setAutoCheckUpdatesEnabled(false)
                assertFalse(repo.providerStore.shouldAutoCheckAppUpdate(nowMs = t0 + 7L * 24 * 60 * 60 * 1000))

                // Persisted across repository restart.
                val reloaded = RhoRepository(dataDir = tempDir, releaseClient = client)
                assertFalse(reloaded.settings.value.autoCheckUpdatesEnabled)
                assertEquals(t0, reloaded.settings.value.lastUpdateCheckAt)
                assertEquals("0.4.0", reloaded.settings.value.lastPromptedUpdateVersion)
                assertEquals("0.4.0", reloaded.providerStore.availableAppUpdate("0.3.0")?.versionName)

                // Backup preserves preference but strips transient release cache.
                val backup = reloaded.backupStore.parseBackupJson(reloaded.backupStore.exportBackupJson()).getOrThrow()
                assertFalse(backup.settings.autoCheckUpdatesEnabled)
                assertEquals(0L, backup.settings.lastUpdateCheckAt)
                assertNull(backup.settings.cachedLatestRelease)
                assertNull(backup.settings.lastPromptedUpdateVersion)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun helperFormattersHandleDatesAndSizes() {
        assertEquals("2026-12-30", formatPublishedDate("2026-12-30T08:00:00Z"))
        assertEquals("2026-12-29", formatPublishedDate("2026-12-29"))
        assertNull(formatPublishedDate(""))
        assertEquals("512 B", formatByteSize(512L))
        assertEquals("512 KB", formatByteSize(512L * 1024L))
        assertEquals("15.0 MB", formatByteSize(15L * 1024L * 1024L))
    }
}
