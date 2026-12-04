/*
 * Ported and adapted from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.liquidglass.app.feature.homework

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.liquidglass.app.data.homework.ChaoxingCookieVault
import com.liquidglass.app.data.homework.ChaoxingHttp
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/**
 * In-app authenticated WebView activity for opening Chaoxing (学习通) assignment/exam pages
 * and attachments cleanly with session Cookie injection, `jsBridge` compatibility, and file picker.
 */
class ChaoxingWebActivity : ComponentActivity() {

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            filePathCallback?.onReceiveValue(uris)
            filePathCallback = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )

        val targetUrl = intent.getStringExtra(EXTRA_URL).orEmpty().ifBlank { "https://i.chaoxing.com" }
        val initialTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "学习通" }

        // Inject encrypted session cookies into WebView CookieManager before first request
        val vault = ChaoxingCookieVault(this)
        val storedCookie = vault.getCookie()
        if (storedCookie.isNotBlank()) {
            ChaoxingCookieVault.injectIntoWebView(storedCookie)
        }

        setContent {
            val isDark = isSystemInDarkTheme()
            MiuixTheme(colors = if (isDark) darkColorScheme() else lightColorScheme()) {
                ChaoxingWebScreen(
                    initialUrl = targetUrl,
                    initialTitle = initialTitle,
                    onBack = { finish() },
                    onOpenExternal = { url ->
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }
                    },
                    onShowFileChooser = { callback, params ->
                        filePathCallback?.onReceiveValue(null)
                        filePathCallback = callback
                        val intent = runCatching { params?.createIntent() }.getOrNull()
                            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                            }
                        runCatching {
                            fileChooserLauncher.launch(intent)
                            true
                        }.getOrElse {
                            filePathCallback?.onReceiveValue(null)
                            filePathCallback = null
                            false
                        }
                    }
                )
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "extra_chaoxing_url"
        private const val EXTRA_TITLE = "extra_chaoxing_title"

        fun open(context: Context, url: String, title: String) {
            val intent = Intent(context, ChaoxingWebActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
            }
            context.startActivity(intent)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ChaoxingWebScreen(
    initialUrl: String,
    initialTitle: String,
    onBack: () -> Unit,
    onOpenExternal: (String) -> Unit,
    onShowFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageTitle by remember { mutableStateOf(initialTitle) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var loadProgress by remember { mutableIntStateOf(0) }

    BackHandler(enabled = true) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(50.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                minWidth = 36.dp,
                minHeight = 36.dp
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = MiuixTheme.colorScheme.onSurface
                )
            }

            Text(
                text = pageTitle,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
            )

            IconButton(
                onClick = { webViewRef?.reload() },
                minWidth = 36.dp,
                minHeight = 36.dp
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = MiuixTheme.colorScheme.onSurface
                )
            }

            IconButton(
                onClick = { onOpenExternal(currentUrl) },
                minWidth = 36.dp,
                minHeight = 36.dp
            ) {
                Icon(
                    imageVector = Icons.Rounded.OpenInBrowser,
                    contentDescription = "浏览器打开",
                    tint = MiuixTheme.colorScheme.onSurface
                )
            }
        }

        if (loadProgress in 1..99) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MiuixTheme.colorScheme.secondaryContainer)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(loadProgress / 100f)
                        .height(2.dp)
                        .background(MiuixTheme.colorScheme.primary)
                )
            }
        } else {
            HorizontalDivider()
        }

        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        setSupportMultipleWindows(true)
                        javaScriptCanOpenWindowsAutomatically = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        userAgentString = ChaoxingHttp.MOBILE_UA
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    // Minimal jsBridge shim so Chaoxing H5 entry buttons navigate inside WebView
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun postNotification(name: String?, param: String?) {
                                val url = Regex("""https?://[^\s"']+""").find(param.orEmpty())?.value
                                if (!url.isNullOrBlank()) {
                                    post { loadUrl(url) }
                                }
                            }
                        },
                        "jsBridge"
                    )

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString().orEmpty()
                            if (u.startsWith("http://") || u.startsWith("https://")) {
                                currentUrl = u
                                return false
                            }
                            return true
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank()) currentUrl = url
                            view?.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let {
                                pageTitle = it
                            }
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            loadProgress = newProgress
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            if (!title.isNullOrBlank() && !title.startsWith("http")) {
                                pageTitle = title
                            }
                        }

                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: Message?
                        ): Boolean {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            val temp = WebView(ctx)
                            temp.webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    v: WebView?,
                                    req: WebResourceRequest?
                                ): Boolean {
                                    val next = req?.url?.toString()
                                    if (!next.isNullOrBlank()) {
                                        temp.destroy()
                                        view?.loadUrl(next)
                                    }
                                    return true
                                }
                            }
                            transport.webView = temp
                            resultMsg.sendToTarget()
                            return true
                        }

                        override fun onShowFileChooser(
                            webView: WebView?,
                            filePathCallback: ValueCallback<Array<Uri>>?,
                            fileChooserParams: FileChooserParams?
                        ): Boolean = onShowFileChooser(filePathCallback, fileChooserParams)
                    }

                    setDownloadListener { url, _, _, _, _ ->
                        onOpenExternal(url)
                    }

                    loadUrl(initialUrl)
                    webViewRef = this
                }
            }
        )
    }
}
