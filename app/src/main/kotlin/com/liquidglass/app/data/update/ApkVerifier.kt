package com.liquidglass.app.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class ParsedApkArchiveInfo(
    val packageName: String,
    val versionCode: Long,
    val versionName: String
)

/** Abstraction allowing deterministic JVM unit tests without mocking Android PackageManager. */
fun interface ApkArchiveInspector {
    fun inspect(apkFile: File): ParsedApkArchiveInfo?
}

class AndroidApkArchiveInspector(private val context: Context) : ApkArchiveInspector {
    @Suppress("DEPRECATION")
    override fun inspect(apkFile: File): ParsedApkArchiveInfo? {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } ?: return null

        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return ParsedApkArchiveInfo(
            packageName = info.packageName.orEmpty(),
            versionCode = vCode,
            versionName = info.versionName.orEmpty()
        )
    }
}

sealed class ApkVerifyResult {
    data class Valid(val sha256: String, val archiveInfo: ParsedApkArchiveInfo) : ApkVerifyResult()
    data class Failed(val reason: String) : ApkVerifyResult()
}

/**
 * Performs all 7 integrity & security validations on a downloaded APK before installation:
 * 1. File exists & matches Release asset `size` (when reported > 0)
 * 2. Computes actual SHA-256 checksum
 * 3. Compares SHA-256 against `zhixu-update.json` (and GitHub asset digest if present)
 * 4. Parses APK package info via Android [PackageManager]
 * 5. Verifies APK `packageName == currentApplicationId`
 * 6. Verifies APK `versionCode == metadata.versionCode`
 * 7. Verifies APK `versionCode > currentVersionCode` (strictly prevents downgrade)
 *
 * On ANY failure, immediately deletes the untrusted APK file so it can never be installed.
 */
class ApkVerifier(
    private val archiveInspector: ApkArchiveInspector
) {

    suspend fun verify(
        apkFile: File,
        update: VerifiedUpdatePackage,
        currentApplicationId: String,
        currentVersionCode: Int
    ): ApkVerifyResult = withContext(Dispatchers.IO) {
        fun failAndDelete(reason: String): ApkVerifyResult.Failed {
            runCatching { if (apkFile.exists()) apkFile.delete() }
            return ApkVerifyResult.Failed(reason)
        }

        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return@withContext failAndDelete("安装包文件不存在或已损坏")
        }

        // 1. Check asset size
        val expectedSize = update.apkAsset.size
        if (expectedSize > 0L && apkFile.length() != expectedSize) {
            return@withContext failAndDelete(
                "安装包大小校验失败（实际 ${apkFile.length()} 字节，预期 $expectedSize 字节）"
            )
        }

        // 2 & 3. Compute and compare SHA-256
        val actualSha256 = runCatching { computeSha256(apkFile) }.getOrNull()
            ?: return@withContext failAndDelete("计算安装包 SHA-256 失败")

        val expectedSha256 = update.metadata.sha256.trim().removePrefix("sha256:").lowercase()
        if (!constantTimeEquals(actualSha256, expectedSha256)) {
            return@withContext failAndDelete("安装包 SHA-256 校验不匹配，已删除不安全文件")
        }

        // Also cross-check GitHub asset digest if GitHub provided a sha256 digest
        val githubDigest = update.apkAsset.digest
            ?.trim()
            ?.takeIf { it.startsWith("sha256:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.lowercase()
        if (!githubDigest.isNullOrBlank() && !constantTimeEquals(actualSha256, githubDigest)) {
            return@withContext failAndDelete("安装包与 GitHub Release 摘要不一致，已删除文件")
        }

        // 4. Parse APK archive metadata
        val archive = archiveInspector.inspect(apkFile)
            ?: return@withContext failAndDelete("无法解析 APK 安装包信息，文件可能已损坏")

        // 5. Package name check
        if (archive.packageName != currentApplicationId) {
            return@withContext failAndDelete(
                "安装包包名不匹配（APK：${archive.packageName}，当前：$currentApplicationId），已禁止安装"
            )
        }

        // 6. Remote metadata versionCode match
        if (archive.versionCode != update.metadata.versionCode.toLong()) {
            return@withContext failAndDelete(
                "APK 版本号（${archive.versionCode}）与元数据（${update.metadata.versionCode}）不一致，已禁止安装"
            )
        }

        // 7. Strict upgrade check (no downgrade allowed)
        if (archive.versionCode <= currentVersionCode.toLong()) {
            return@withContext failAndDelete(
                "安装包版本（${archive.versionCode}）不高于当前已安装版本（$currentVersionCode），禁止降级安装"
            )
        }

        ApkVerifyResult.Valid(sha256 = actualSha256, archiveInfo = archive)
    }

    companion object {
        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val read = fis.read(buf)
                    if (read == -1) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) {
                diff = diff or (a[i].code xor b[i].code)
            }
            return diff == 0
        }
    }
}
