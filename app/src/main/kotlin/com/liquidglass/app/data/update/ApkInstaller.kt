package com.liquidglass.app.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

sealed class ApkInstallLaunchResult {
    data object LaunchedSystemInstaller : ApkInstallLaunchResult()
    data class NeedsUnknownSourcesPermission(val settingsIntent: Intent) : ApkInstallLaunchResult()
    data class Failed(val message: String) : ApkInstallLaunchResult()
}

/**
 * Invokes the official Android system APK installer via [FileProvider] with full user confirmation
 * and Android signature preservation (never attempts silent install or permission bypass).
 */
object ApkInstaller {

    fun canRequestPackageInstalls(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun buildUnknownSourcesSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /**
     * Checks Android 8+ "Install unknown apps" permission ONLY when user explicitly initiates install;
     * if granted, opens the Android system package installer for [apkFile].
     */
    fun launchInstall(context: Context, apkFile: File): ApkInstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Failed("安装包文件不存在，请重新下载")
        }

        if (!canRequestPackageInstalls(context)) {
            return ApkInstallLaunchResult.NeedsUnknownSourcesPermission(
                buildUnknownSourcesSettingsIntent(context)
            )
        }

        return runCatching {
            val authority = "${context.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ApkInstallLaunchResult.LaunchedSystemInstaller
        }.getOrElse { err ->
            ApkInstallLaunchResult.Failed(err.message ?: "无法调起系统安装程序，请检查系统设置")
        }
    }
}
