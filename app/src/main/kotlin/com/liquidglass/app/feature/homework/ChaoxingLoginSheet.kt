/*
 * Login flow adapted from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.feature.homework

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.liquidglass.app.data.homework.ChaoxingCookieVault
import com.liquidglass.app.data.homework.ChaoxingHttp
import com.liquidglass.app.ui.components.MiuixHalfSheet
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Unified MIUIX Half-Sheet for authenticating Chaoxing (学习通):
 * - Tab 0: Built-in WebView login (auto-harvests cookies across all 7 Chaoxing subdomains once logged in).
 * - Tab 1: Manual Cookie paste fallback (stored encrypted via Android Keystore AES-256-GCM).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ChaoxingLoginSheet(
    show: Boolean,
    authSummary: String,
    isLoggedIn: Boolean,
    onDismiss: () -> Unit,
    onCookieCaptured: (String) -> Unit,
    onLogout: () -> Unit
) {
    var modeTab by remember { mutableIntStateOf(0) }
    var manualCookie by remember { mutableStateOf("") }
    var webHint by remember { mutableStateOf("请登录学习通账号，登录成功后会自动读取会话凭据并同步作业") }
    var capturedOnce by remember(show) { mutableStateOf(false) }

    MiuixHalfSheet(
        show = show,
        title = "学习通账号授权",
        subtitle = authSummary,
        onDismissRequest = onDismiss
    ) { isSettledOpen ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TabRowWithContour(
                tabs = listOf("网页登录（推荐）", "手动粘贴 Cookie"),
                selectedTabIndex = modeTab,
                onTabSelected = { modeTab = it }
            )

            if (modeTab == 0) {
                Text(
                    text = webHint,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSettledOpen) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(340.dp),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    setBackgroundColor(android.graphics.Color.WHITE)
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        userAgentString = ChaoxingHttp.MOBILE_UA
                                    }
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean = false

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            val u = url.orEmpty()
                                            val isHomeOrMooc = (
                                                u.contains("i.chaoxing.com") ||
                                                    u.contains("mooc1") ||
                                                    u.contains("mooc2")
                                                ) && !u.contains("passport2.chaoxing.com/login")
                                            if (isHomeOrMooc && !capturedOnce) {
                                                val harvested = ChaoxingCookieVault.harvestFromWebView()
                                                if (ChaoxingCookieVault.hasAuthCookieKeys(harvested)) {
                                                    capturedOnce = true
                                                    webHint = "已捕获登录凭据，正在同步作业…"
                                                    onCookieCaptured(harvested)
                                                }
                                            }
                                        }
                                    }

                                    loadUrl(ChaoxingCookieVault.LOGIN_URL)
                                }
                            }
                        )
                    } else {
                        Text(
                            text = "正在加载学习通登录页…",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "手动读取当前会话",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = {
                            val harvested = ChaoxingCookieVault.harvestFromWebView()
                            if (ChaoxingCookieVault.hasAuthCookieKeys(harvested)) {
                                onCookieCaptured(harvested)
                            } else {
                                webHint = "尚未检测到有效登录状态，请先完成登录"
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (isLoggedIn) {
                        TextButton(
                            text = "退出登录",
                            onClick = {
                                onLogout()
                                onDismiss()
                            },
                            modifier = Modifier.weight(0.55f)
                        )
                    }
                }
            } else {
                Text(
                    text = "粘贴从浏览器复制的学习通 Cookie 字符串（仅加密存储在本机 Keystore 中，不上传、不记录明文日志）。",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
                TextField(
                    value = manualCookie,
                    onValueChange = { manualCookie = it },
                    label = "UID=...; _uid=...; vc3=...; fid=...",
                    maxLines = 4
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        text = "保存并同步",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = manualCookie.trim().contains("="),
                        onClick = {
                            onCookieCaptured(manualCookie)
                            manualCookie = ""
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (isLoggedIn) {
                        TextButton(
                            text = "退出登录",
                            onClick = {
                                onLogout()
                                onDismiss()
                            },
                            modifier = Modifier.weight(0.55f)
                        )
                    }
                }
            }

            Text(
                text = "本功能仅用于查看学习通作业与题目信息，不提供自动答题或自动提交功能。",
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f)
            )
        }
    }
}
