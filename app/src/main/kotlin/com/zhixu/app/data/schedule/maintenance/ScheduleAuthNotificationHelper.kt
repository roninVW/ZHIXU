package com.zhixu.app.data.schedule.maintenance

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zhixu.app.MainActivity
import com.zhixu.app.R
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource

/**
 * Local notification helper for:
 * 1. High-priority credential expiry alerts when the app is in the background or not running.
 * 2. One-shot VPN credential capture & verification success notification so users can return
 *    straight to ZHIXU without hunting for the app icon.
 *
 * Strictly forbids including cookies, tokens, passwords, or raw credential fields in any
 * notification text or Intent extras, and never launches Activities from the background.
 */
object ScheduleAuthNotificationHelper {
    const val CHANNEL_CREDENTIAL_EXPIRY = "zhixu_credential_expiry"
    const val CHANNEL_VPN_CAPTURE_SUCCESS = "zhixu_vpn_capture_success"

    private const val NOTIFICATION_ID_CREDENTIAL_EXPIRY = 31001
    private const val NOTIFICATION_ID_VPN_CAPTURE_SUCCESS = 31002
    private const val REQUEST_CODE_OPEN_AUTH = 31101
    private const val REQUEST_CODE_VPN_SUCCESS = 31102

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (nm.getNotificationChannel(CHANNEL_CREDENTIAL_EXPIRY) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CREDENTIAL_EXPIRY,
                    "凭证过期提醒",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "课表登录凭证或令牌失效时提醒重新授权"
                    enableVibration(true)
                    setShowBadge(true)
                }
            )
        }

        if (nm.getNotificationChannel(CHANNEL_VPN_CAPTURE_SUCCESS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_VPN_CAPTURE_SUCCESS,
                    "VPN 凭证获取通知",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "临时 VPN 成功获取并验证完整凭证后通知快速返回知序"
                    enableVibration(true)
                    setShowBadge(false)
                }
            )
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Posts a high-priority local notification when credentials expire while the app is not in
     * foreground. Clicking directly routes to ZHIXU's credential acquisition interface.
     *
     * Returns true if posted, false if skipped (e.g. missing Android 13+ notification permission).
     */
    fun notifyCredentialExpired(
        context: Context,
        source: ScheduleSchoolSource,
        detailHint: String
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

        val intent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_SCHEDULE_AUTH_DEEP_LINK
            putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_SCHEDULE_AUTH)
            putExtra(MainActivity.EXTRA_AUTH_SOURCE_ID, source.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            REQUEST_CODE_OPEN_AUTH,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val safeBody = buildString {
            append("${source.shortName}登录凭证已失效，后台同步已暂停。")
            if (detailHint.isNotBlank()) {
                append("点击立即重新获取凭证。")
            }
        }

        val notification = NotificationCompat.Builder(appContext, CHANNEL_CREDENTIAL_EXPIRY)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("知序凭证已过期，需重新授权")
            .setContentText(safeBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(safeBody))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(0, "重新获取凭证", contentPi)
            .build()

        return runCatching {
            nm.notify(NOTIFICATION_ID_CREDENTIAL_EXPIRY, notification)
            true
        }.getOrDefault(false)
    }

    fun cancelCredentialExpiredNotification(context: Context) {
        val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(NOTIFICATION_ID_CREDENTIAL_EXPIRY) }
    }

    /**
     * Posts a one-shot local notification after VPN capture obtains complete credentials AND
     * validates them successfully against the server.
     *
     * Clicking brings the user straight back to ZHIXU's Schedule page with synced status.
     */
    fun notifyVpnCaptureVerifiedSuccess(
        context: Context,
        syncedSummary: String = "已完成凭证校验并恢复课表同步，点击返回知序查看课程"
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannels(appContext)
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false

        val intent = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_VPN_CAPTURE_SUCCESS_DEEP_LINK
            putExtra(MainActivity.EXTRA_OPEN_DESTINATION, MainActivity.DESTINATION_VPN_CAPTURE_SUCCESS)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            REQUEST_CODE_VPN_SUCCESS,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_VPN_CAPTURE_SUCCESS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("凭证获取成功")
            .setContentText(syncedSummary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(syncedSummary))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(0, "返回知序", contentPi)
            .build()

        return runCatching {
            nm.notify(NOTIFICATION_ID_VPN_CAPTURE_SUCCESS, notification)
            true
        }.getOrDefault(false)
    }
}
