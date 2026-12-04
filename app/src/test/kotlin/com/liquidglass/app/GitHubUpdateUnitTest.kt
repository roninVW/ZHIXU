package com.liquidglass.app

import com.liquidglass.app.data.update.ApkArchiveInspector
import com.liquidglass.app.data.update.ApkDownloadOutcome
import com.liquidglass.app.data.update.ApkDownloader
import com.liquidglass.app.data.update.ApkVerifier
import com.liquidglass.app.data.update.ApkVerifyResult
import com.liquidglass.app.data.update.GitHubRelease
import com.liquidglass.app.data.update.GitHubReleaseAsset
import com.liquidglass.app.data.update.GitHubReleaseService
import com.liquidglass.app.data.update.ParsedApkArchiveInfo
import com.liquidglass.app.data.update.UpdateCacheStore
import com.liquidglass.app.data.update.UpdateChecker
import com.liquidglass.app.data.update.UpdateMetadata
import com.liquidglass.app.data.update.UpdateRepository
import com.liquidglass.app.data.update.UpdateUiState
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class GitHubUpdateUnitTest {

    private val appId = "com.liquidglass.app"
    private val validSha = "a".repeat(64)

    private fun sampleRelease(
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: List<GitHubReleaseAsset> = listOf(
            GitHubReleaseAsset("zhixu-update.json", "https://example.com/zhixu-update.json", 256),
            GitHubReleaseAsset("ZHIXU-1.2.0.apk", "https://example.com/ZHIXU-1.2.0.apk", 10240)
        )
    ) = GitHubRelease(
        tagName = "v1.2.0",
        name = "知序 v1.2.0",
        body = "## 更新内容\n- 新增一言模块",
        htmlUrl = "https://github.com/roninVW/ZHIXU/releases/tag/v1.2.0",
        publishedAt = "2026-12-04T12:00:00Z",
        prerelease = prerelease,
        draft = draft,
        assets = assets
    )

    private fun sampleMetaJson(
        versionCode: Int = 2,
        versionName: String = "1.2.0",
        applicationId: String = appId,
        apkAssetName: String = "ZHIXU-1.2.0.apk",
        sha256: String = validSha,
        minSupported: Int = 1,
        forceUpdate: Boolean = false
    ) = """
        {
          "schemaVersion": 1,
          "applicationId": "$applicationId",
          "versionName": "$versionName",
          "versionCode": $versionCode,
          "minSupportedVersionCode": $minSupported,
          "apkAssetName": "$apkAssetName",
          "sha256": "$sha256",
          "forceUpdate": $forceUpdate
        }
    """.trimIndent()

    @Test
    fun updateChecker_ignoresDraftAndPrereleaseAndComparesStrictlyByVersionCode() {
        // Draft & prerelease must never be treated as official releases
        assertEquals(
            UpdateUiState.NoRelease,
            UpdateChecker.evaluate(sampleRelease(draft = true), sampleMetaJson(2), appId, 1)
        )
        assertEquals(
            UpdateUiState.NoRelease,
            UpdateChecker.evaluate(sampleRelease(prerelease = true), sampleMetaJson(2), appId, 1)
        )

        // Remote versionCode > local -> UpdateAvailable
        val newer = UpdateChecker.evaluate(sampleRelease(), sampleMetaJson(versionCode = 2), appId, localVersionCode = 1)
        assertTrue(newer is UpdateUiState.UpdateAvailable)
        assertFalse((newer as UpdateUiState.UpdateAvailable).update.isMandatory)

        // Remote versionCode == local -> UpToDate (even if versionName string differs!)
        val same = UpdateChecker.evaluate(
            sampleRelease(),
            sampleMetaJson(versionCode = 2, versionName = "9.9.9-beta"),
            appId,
            localVersionCode = 2
        )
        assertTrue(same is UpdateUiState.UpToDate)

        // Remote versionCode < local -> UpToDate (NEVER prompts downgrade)
        val older = UpdateChecker.evaluate(sampleRelease(), sampleMetaJson(versionCode = 1), appId, localVersionCode = 3)
        assertTrue(older is UpdateUiState.UpToDate)

        // Mandatory when forceUpdate=true OR local < minSupportedVersionCode
        val forced = UpdateChecker.evaluate(
            sampleRelease(),
            sampleMetaJson(versionCode = 5, minSupported = 4, forceUpdate = false),
            appId,
            localVersionCode = 2
        )
        assertTrue(forced is UpdateUiState.UpdateAvailable)
        assertTrue((forced as UpdateUiState.UpdateAvailable).update.isMandatory)
        assertTrue(forced.update.belowMinSupported)
    }

    @Test
    fun updateChecker_detectsMissingMetadataMissingApkAndWrongApplicationId() {
        // Missing zhixu-update.json
        val noJson = UpdateChecker.evaluate(sampleRelease(), null, appId, 1)
        assertTrue(noJson is UpdateUiState.Error && noJson.kind == UpdateUiState.ErrorKind.INCOMPLETE_METADATA)

        // APK listed in metadata missing from Release assets
        val noApk = UpdateChecker.evaluate(
            sampleRelease(assets = listOf(GitHubReleaseAsset("zhixu-update.json", "https://e/j", 100))),
            sampleMetaJson(2),
            appId,
            1
        )
        assertTrue(noApk is UpdateUiState.Error && noApk.kind == UpdateUiState.ErrorKind.INCOMPLETE_METADATA)

        // Wrong applicationId in metadata
        val wrongPkg = UpdateChecker.evaluate(
            sampleRelease(),
            sampleMetaJson(2, applicationId = "com.other.app"),
            appId,
            1
        )
        assertTrue(wrongPkg is UpdateUiState.Error && wrongPkg.kind == UpdateUiState.ErrorKind.INCOMPLETE_METADATA)
    }

    @Test
    fun repositoryAndDownloaderAndVerifier_fullEndToEndWithLocalHttpServerAndEtagCache() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val fakeApkBytes = "PK\u0003\u0004ZHIXU_FAKE_APK_PAYLOAD_FOR_SHA256_TEST".toByteArray(Charsets.UTF_8)
        val tempFileForHash = Files.createTempFile("hash_ref", ".apk").toFile()
        tempFileForHash.writeBytes(fakeApkBytes)
        val expectedSha = ApkVerifier.computeSha256(tempFileForHash)
        tempFileForHash.delete()

        var mode = "NO_RELEASE" // NO_RELEASE | VALID | RATE_LIMIT
        val apiHits = AtomicInteger(0)

        server.createContext("/repos/roninVW/ZHIXU/releases/latest") { ex ->
            apiHits.incrementAndGet()
            when (mode) {
                "NO_RELEASE" -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.responseBody.close()
                }
                "RATE_LIMIT" -> {
                    ex.responseHeaders.add("X-RateLimit-Remaining", "0")
                    ex.sendResponseHeaders(403, 0)
                    ex.responseBody.close()
                }
                "VALID" -> {
                    val reqEtag = ex.requestHeaders.getFirst("If-None-Match")
                    if (reqEtag == "\"etag-v2\"") {
                        ex.sendResponseHeaders(304, -1)
                        ex.responseBody.close()
                        return@createContext
                    }
                    val relJson = """
                        {
                          "tag_name": "v1.1.0",
                          "name": "知序 v1.1.0",
                          "body": "## 更新日志\n- 新增 GitHub 更新模块",
                          "html_url": "https://github.com/roninVW/ZHIXU/releases/tag/v1.1.0",
                          "published_at": "2026-12-04T14:00:00Z",
                          "prerelease": false,
                          "draft": false,
                          "assets": [
                            {
                              "name": "README_NOTES.txt",
                              "browser_download_url": "$baseUrl/assets/notes.txt",
                              "size": 10,
                              "content_type": "text/plain"
                            },
                            {
                              "name": "zhixu-update.json",
                              "browser_download_url": "$baseUrl/assets/zhixu-update.json",
                              "size": 256,
                              "content_type": "application/json"
                            },
                            {
                              "name": "ZHIXU-1.1.0.apk",
                              "browser_download_url": "$baseUrl/assets/ZHIXU-1.1.0.apk",
                              "size": ${fakeApkBytes.size},
                              "content_type": "application/vnd.android.package-archive",
                              "digest": "sha256:$expectedSha"
                            }
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("ETag", "\"etag-v2\"")
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, relJson.size.toLong())
                    ex.responseBody.use { it.write(relJson) }
                }
            }
        }

        server.createContext("/assets/zhixu-update.json") { ex ->
            val meta = sampleMetaJson(
                versionCode = 2,
                versionName = "1.1.0",
                apkAssetName = "ZHIXU-1.1.0.apk",
                sha256 = expectedSha
            ).toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, meta.size.toLong())
            ex.responseBody.use { it.write(meta) }
        }

        server.createContext("/assets/ZHIXU-1.1.0.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/vnd.android.package-archive")
            ex.sendResponseHeaders(200, fakeApkBytes.size.toLong())
            ex.responseBody.use { it.write(fakeApkBytes) }
        }

        server.start()
        val tempUpdatesDir = Files.createTempDirectory("apk_updates_test").toFile()
        try {
            val service = GitHubReleaseService(latestReleaseApiUrl = "$baseUrl/repos/roninVW/ZHIXU/releases/latest")
            val memCache = InMemoryUpdateCache()
            val repo = UpdateRepository(service, memCache, appId, localVersionCode = 1)

            // 1. Empty repository (HTTP 404) -> NoRelease
            assertEquals(UpdateUiState.NoRelease, repo.checkForUpdates(1000L))

            // 2. Valid Release -> finds metadata & APK even though asset #0 is README_NOTES.txt
            mode = "VALID"
            val res1 = repo.checkForUpdates(2000L)
            assertTrue(res1 is UpdateUiState.UpdateAvailable)
            val updatePkg = (res1 as UpdateUiState.UpdateAvailable).update
            assertEquals("ZHIXU-1.1.0.apk", updatePkg.apkAsset.name)
            assertEquals("\"etag-v2\"", memCache.getEtag())

            // 3. Conditional ETag request returns 304 Not Modified and reuses cached release cleanly
            val res304 = repo.checkForUpdates(3000L)
            assertTrue(res304 is UpdateUiState.UpdateAvailable)

            // 4. Rate limit error preserves cached release without wiping cache
            mode = "RATE_LIMIT"
            val rateErr = repo.checkForUpdates(4000L)
            assertTrue(rateErr is UpdateUiState.Error && rateErr.kind == UpdateUiState.ErrorKind.RATE_LIMITED)
            assertTrue(repo.loadCachedEvaluation() is UpdateUiState.UpdateAvailable)

            // 5. Stream download APK cleanly & verify all 7 security checks!
            val downloader = ApkDownloader(tempUpdatesDir)
            val dl = downloader.download(updatePkg) { _, _, _ -> }
            assertTrue(dl is ApkDownloadOutcome.Success)
            val apkFile = (dl as ApkDownloadOutcome.Success).apkFile
            assertTrue(apkFile.exists())

            // 5a. Valid archive info -> Verified!
            val goodVerifier = ApkVerifier(ApkArchiveInspector {
                ParsedApkArchiveInfo(packageName = appId, versionCode = 2L, versionName = "1.1.0")
            })
            assertTrue(goodVerifier.verify(apkFile, updatePkg, appId, 1) is ApkVerifyResult.Valid)

            // 5b. Wrong package name -> Rejected & untrusted APK DELETED!
            val wrongPkgVerifier = ApkVerifier(ApkArchiveInspector {
                ParsedApkArchiveInfo(packageName = "com.evil.spoof", versionCode = 2L, versionName = "1.1.0")
            })
            val failPkg = wrongPkgVerifier.verify(apkFile, updatePkg, appId, 1)
            assertTrue(failPkg is ApkVerifyResult.Failed)
            assertFalse("Untrusted APK must be deleted on verification failure", apkFile.exists())

            // 5c. Re-download & test wrong SHA-256 -> Rejected & DELETED!
            val dl2 = downloader.download(updatePkg) { _, _, _ -> }
            val apkFile2 = (dl2 as ApkDownloadOutcome.Success).apkFile
            val tamperedPkg = updatePkg.copy(
                metadata = updatePkg.metadata.copy(sha256 = "f".repeat(64))
            )
            val failSha = goodVerifier.verify(apkFile2, tamperedPkg, appId, 1)
            assertTrue(failSha is ApkVerifyResult.Failed)
            assertFalse("Tampered SHA-256 APK must be deleted", apkFile2.exists())
        } finally {
            server.stop(0)
            tempUpdatesDir.deleteRecursively()
        }
    }

    private class InMemoryUpdateCache : UpdateCacheStore {
        private var lastChecked = 0L
        private var etag: String? = null
        private var relJson: String? = null
        private var metaJson: String? = null

        override fun getLastCheckedAt(): Long = lastChecked
        override fun setLastCheckedAt(epochMillis: Long) { lastChecked = epochMillis }
        override fun getEtag(): String? = etag
        override fun getCachedReleaseJson(): String? = relJson
        override fun getCachedMetadataJson(): String? = metaJson
        override fun saveCachedRelease(etag: String?, releaseJson: String, metadataJson: String?) {
            this.etag = etag
            this.relJson = releaseJson
            this.metaJson = metadataJson
        }
    }
}
