package com.zhixu.app

import com.zhixu.app.data.update.ApkArchiveInspector
import com.zhixu.app.data.update.ApkDownloadOutcome
import com.zhixu.app.data.update.ApkDownloader
import com.zhixu.app.data.update.ApkVerifier
import com.zhixu.app.data.update.ApkVerifyResult
import com.zhixu.app.data.update.GitHubRelease
import com.zhixu.app.data.update.GitHubReleaseAsset
import com.zhixu.app.data.update.GitHubReleaseService
import com.zhixu.app.data.update.GiteeReleaseService
import com.zhixu.app.data.update.ParsedApkArchiveInfo
import com.zhixu.app.data.update.SharedPrefsUpdateCacheStore
import com.zhixu.app.data.update.UpdateCacheStore
import com.zhixu.app.data.update.UpdateChannel
import com.zhixu.app.data.update.UpdateChecker
import com.zhixu.app.data.update.UpdateMetadata
import com.zhixu.app.data.update.UpdateRepository
import com.zhixu.app.data.update.UpdateUiState
import com.zhixu.app.feature.update.formatIsoTimestamp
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

    private val appId = "com.zhixu.app"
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
            val service = GitHubReleaseService(
                latestReleaseApiUrl = "$baseUrl/repos/roninVW/ZHIXU/releases/latest",
                requireHttps = false
            )
            val memCache = InMemoryUpdateCache()
            val repo = UpdateRepository(
                service = service,
                cache = memCache,
                localApplicationId = appId,
                localVersionCode = 1,
                requireHttpsDownloadUrl = false
            )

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
            val downloader = ApkDownloader(tempUpdatesDir, requireHttps = false)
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

    @Test
    fun giteeChannel_defaultsToGiteeParsesApiV5RedirectsSeparatesCacheAndEnforcesHttps() = runBlocking {
        // 1. Default channel is Gitee & per-channel cache prefs are strictly isolated
        assertEquals(UpdateChannel.GITEE, UpdateChannel.DEFAULT)
        assertEquals(UpdateChannel.GITEE, UpdateChannel.fromId(null))
        assertEquals(UpdateChannel.GITEE, UpdateChannel.fromId("unknown"))
        assertEquals(UpdateChannel.GITHUB, UpdateChannel.fromId("github"))
        assertTrue(
            SharedPrefsUpdateCacheStore.prefsNameFor(UpdateChannel.GITEE) !=
                SharedPrefsUpdateCacheStore.prefsNameFor(UpdateChannel.GITHUB)
        )
        assertEquals("https://gitee.com/Okia114/ZHIXU", UpdateChannel.GITEE.repoPageUrl)
        assertEquals("https://gitee.com/Okia114/ZHIXU/releases/tag/v1.3.0", UpdateChannel.GITEE.releaseTagPageUrl("v1.3.0"))

        // 2. Timestamp formatter handles both Gitee (+08:00) and GitHub (Z) ISO formats
        assertTrue(formatIsoTimestamp("2026-12-07T13:33:28+08:00").startsWith("2026-12-07 "))
        assertTrue(formatIsoTimestamp("2026-12-07T05:33:28Z").startsWith("2026-12-07 "))

        // 3. Enforce HTTPS before downloading APK or fetching manifest
        val insecureRelease = sampleRelease(
            assets = listOf(
                GitHubReleaseAsset("zhixu-update.json", "https://gitee.com/Okia114/ZHIXU/releases/download/v1.3.0/zhixu-update.json", -1L),
                GitHubReleaseAsset("ZHIXU-1.3.0.apk", "http://insecure.example.com/ZHIXU-1.3.0.apk", -1L)
            )
        )
        val httpsRejected = UpdateChecker.evaluate(
            release = insecureRelease,
            rawMetadataJson = sampleMetaJson(versionCode = 4, versionName = "1.3.0", apkAssetName = "ZHIXU-1.3.0.apk"),
            localApplicationId = appId,
            localVersionCode = 3,
            channel = UpdateChannel.GITEE,
            requireHttpsDownloadUrl = true
        )
        assertTrue(httpsRejected is UpdateUiState.Error && httpsRejected.kind == UpdateUiState.ErrorKind.INCOMPLETE_METADATA)
        assertEquals(UpdateChannel.GITEE, (httpsRejected as UpdateUiState.Error).channel)

        val tempUpdatesDir = Files.createTempDirectory("gitee_apk_updates_test").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val fakeApkBytes = "PK\u0003\u0004ZHIXU_GITEE_REDIRECT_APK_PAYLOAD".toByteArray(Charsets.UTF_8)
        val tmpRef = Files.createTempFile("gitee_sha_ref", ".apk").toFile()
        tmpRef.writeBytes(fakeApkBytes)
        val expectedSha = ApkVerifier.computeSha256(tmpRef)
        tmpRef.delete()

        var giteeMode = "VALID" // VALID | MISSING_APK | ERROR_500

        // Gitee API v5 schema: no html_url, no draft, created_at (+08:00), no asset size, includes source zip/tar.gz
        server.createContext("/api/v5/repos/Okia114/ZHIXU/releases/latest") { ex ->
            when (giteeMode) {
                "ERROR_500" -> {
                    ex.sendResponseHeaders(500, 0)
                    ex.responseBody.close()
                }
                "MISSING_APK" -> {
                    val body = """
                        {
                          "id": 1418275,
                          "tag_name": "v1.3.0",
                          "prerelease": false,
                          "name": "知序 ZHIXU v1.3.0",
                          "body": "## Gitee 发布",
                          "created_at": "2026-12-07T14:00:00+08:00",
                          "assets": [
                            {"browser_download_url": "$baseUrl/gitee/download/v1.3.0/zhixu-update.json", "name": "zhixu-update.json"},
                            {"browser_download_url": "$baseUrl/gitee/archive/v1.3.0.zip", "name": "v1.3.0.zip"}
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                else -> {
                    val reqEtag = ex.requestHeaders.getFirst("If-None-Match")
                    if (reqEtag == "W/\"gitee-etag-v4\"") {
                        ex.sendResponseHeaders(304, -1)
                        ex.responseBody.close()
                        return@createContext
                    }
                    val body = """
                        {
                          "id": 1418276,
                          "tag_name": "v1.3.0",
                          "prerelease": false,
                          "name": "知序 ZHIXU v1.3.0",
                          "body": "## Gitee 发布\n- 新增 Gitee 更新源",
                          "created_at": "2026-12-07T14:00:00+08:00",
                          "assets": [
                            {"browser_download_url": "$baseUrl/gitee/download/v1.3.0/zhixu-update.json", "name": "zhixu-update.json"},
                            {"browser_download_url": "$baseUrl/gitee/download/v1.3.0/ZHIXU-1.3.0.apk", "name": "ZHIXU-1.3.0.apk"},
                            {"browser_download_url": "$baseUrl/gitee/archive/v1.3.0.zip", "name": "v1.3.0.zip"}
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("ETag", "W/\"gitee-etag-v4\"")
                    ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            }
        }

        // Gitee-style 302 redirect to CDN URL serving text/plain JSON & octet-stream APK
        server.createContext("/gitee/download/v1.3.0/zhixu-update.json") { ex ->
            ex.responseHeaders.add("Location", "$baseUrl/foruda/attach_file/zhixu-update.json")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/foruda/attach_file/zhixu-update.json") { ex ->
            val meta = sampleMetaJson(
                versionCode = 4,
                versionName = "1.3.0",
                apkAssetName = "ZHIXU-1.3.0.apk",
                sha256 = expectedSha
            ).toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            ex.sendResponseHeaders(200, meta.size.toLong())
            ex.responseBody.use { it.write(meta) }
        }
        server.createContext("/gitee/download/v1.3.0/ZHIXU-1.3.0.apk") { ex ->
            ex.responseHeaders.add("Location", "$baseUrl/foruda/attach_file/ZHIXU-1.3.0.apk")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/foruda/attach_file/ZHIXU-1.3.0.apk") { ex ->
            ex.responseHeaders.add("Content-Type", "application/octet-stream")
            ex.sendResponseHeaders(200, fakeApkBytes.size.toLong())
            ex.responseBody.use { it.write(fakeApkBytes) }
        }

        server.start()
        try {
            val giteeService = GiteeReleaseService(
                latestReleaseApiUrl = "$baseUrl/api/v5/repos/Okia114/ZHIXU/releases/latest",
                requireHttps = false
            )
            val giteeCache = InMemoryUpdateCache()
            val giteeRepo = UpdateRepository(
                service = giteeService,
                cache = giteeCache,
                localApplicationId = appId,
                localVersionCode = 3,
                requireHttpsDownloadUrl = false
            )

            // 4. Gitee release check follows 302 redirect, parses text/plain manifest, synthesizes Gitee tag URL
            val res = giteeRepo.checkForUpdates(10_000L)
            assertTrue(res is UpdateUiState.UpdateAvailable)
            val pkg = (res as UpdateUiState.UpdateAvailable).update
            assertEquals(UpdateChannel.GITEE, pkg.channel)
            assertEquals("https://gitee.com/Okia114/ZHIXU/releases/tag/v1.3.0", pkg.release.htmlUrl)
            assertEquals("2026-12-07T14:00:00+08:00", pkg.release.publishedAt)
            assertEquals(-1L, pkg.apkAsset.size)
            assertEquals("W/\"gitee-etag-v4\"", giteeCache.getEtag())

            // 5. ETag 304 Not Modified reuses Gitee cache cleanly
            val res304 = giteeRepo.checkForUpdates(20_000L)
            assertTrue(res304 is UpdateUiState.UpdateAvailable)

            // 6. Strict HTTPS downloader rejects http:// URL when requireHttps=true
            val strictDownloader = ApkDownloader(tempUpdatesDir, requireHttps = true)
            val blocked = strictDownloader.download(pkg) { _, _, _ -> }
            assertTrue(blocked is ApkDownloadOutcome.Failed)

            // 7. Streaming download follows Gitee 302 redirect & passes ApkVerifier even when asset size == -1
            val testDownloader = ApkDownloader(tempUpdatesDir, requireHttps = false)
            val dl = testDownloader.download(pkg) { _, _, _ -> }
            assertTrue(dl is ApkDownloadOutcome.Success)
            val apkFile = (dl as ApkDownloadOutcome.Success).apkFile
            val verifier = ApkVerifier(ApkArchiveInspector {
                ParsedApkArchiveInfo(packageName = appId, versionCode = 4L, versionName = "1.3.0")
            })
            assertTrue(verifier.verify(apkFile, pkg, appId, 3) is ApkVerifyResult.Valid)

            // 8. Missing APK on Gitee returns explicit INCOMPLETE_METADATA without fabricating URLs
            giteeMode = "MISSING_APK"
            val freshCache = InMemoryUpdateCache()
            val freshRepo = UpdateRepository(giteeService, freshCache, appId, 3, requireHttpsDownloadUrl = false)
            val missing = freshRepo.checkForUpdates(30_000L)
            assertTrue(missing is UpdateUiState.Error && missing.kind == UpdateUiState.ErrorKind.INCOMPLETE_METADATA)
            assertEquals(UpdateChannel.GITEE, (missing as UpdateUiState.Error).channel)

            // 9. Gitee server error preserves previously cached valid Gitee release & stays on Gitee (no silent switch)
            giteeMode = "ERROR_500"
            val errRes = giteeRepo.checkForUpdates(40_000L)
            assertTrue(errRes is UpdateUiState.Error && errRes.channel == UpdateChannel.GITEE)
            assertTrue(giteeRepo.loadCachedEvaluation() is UpdateUiState.UpdateAvailable)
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
