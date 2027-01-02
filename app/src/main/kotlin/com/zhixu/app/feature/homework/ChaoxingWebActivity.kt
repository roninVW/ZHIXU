/*
 * Ported and adapted from xuexitong-tool (https://github.com/roninVW/xuexitong-tool)
 * Original work Copyright (c) 2026 roninVW — Licensed under the MIT License.
 */
package com.zhixu.app.feature.homework

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.util.Base64
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.zhixu.app.data.homework.AttachmentDownloadState
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingParsers
import com.zhixu.app.data.homework.ChaoxingPreviewImageSaver
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.LocalFileOpener
import com.zhixu.app.data.homework.LocalSavedFile
import com.zhixu.app.data.homework.PreviewImageSaveOutcome
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.ValidatedImagePayload
import com.zhixu.app.data.homework.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import com.zhixu.app.ui.adaptive.AppUiThemeStore
import com.zhixu.app.ui.adaptive.AppUiThemeStyle
import com.zhixu.app.ui.adaptive.HorizontalDivider
import com.zhixu.app.ui.adaptive.IconButton
import com.zhixu.app.ui.adaptive.LocalUiThemeStyle
import com.zhixu.app.ui.adaptive.TextButton
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import kotlin.coroutines.resume

/**
 * In-app authenticated WebView activity for opening Chaoxing (学习通) assignment/exam pages
 * and attachment preview pages (`ananas/modules/pub/preview.html?objectid=...`) reliably:
 * - Synchronously flushes Chaoxing session cookies (with `SameSite=None; Secure` + third-party
 *   cookies enabled) across all Chaoxing viewer & CDN origins BEFORE `WebView.loadUrl()`.
 * - Uses desktop Chrome UA on `/ananas/` document preview pages so Chaoxing renders the full
 *   HTML5 multi-page viewer instead of a mobile-app redirect stub; preserves mobile UA for
 *   `/work/phone/doHomeWork`.
 * - Tracks real nested `<iframe>` readiness, rendered `<img>`/`<canvas>` pages, HTTP/network/SSL
 *   errors (never bypassing SSL or relaxing file-URL security), and fixes collapsed zero-height
 *   viewer iframes automatically.
 * - Extracts live rendered preview media directly from the active preview WebView when saving into
 *   the homework's Collection.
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

        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            runCatching { WebView.setWebContentsDebuggingEnabled(true) }
        }

        val targetUrl = intent.getStringExtra(EXTRA_URL).orEmpty().ifBlank { "https://i.chaoxing.com" }
        val initialTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "学习通" }
        val taskKey = intent.getStringExtra(EXTRA_TASK_KEY).orEmpty()
        val taskTitle = intent.getStringExtra(EXTRA_TASK_TITLE).orEmpty().ifBlank { initialTitle }
        val courseId = intent.getStringExtra(EXTRA_COURSE_ID).orEmpty()
        val courseName = intent.getStringExtra(EXTRA_COURSE_NAME).orEmpty()
        val subjectCode = intent.getStringExtra(EXTRA_SUBJECT_CODE).orEmpty()
        val resolvedSubject = if (subjectCode.isNotBlank()) {
            Subject.fromCode(subjectCode)
        } else if (courseName.isNotBlank()) {
            SubjectClassifier.classify(courseName)
        } else {
            Subject.OTHER
        }

        val vault = ChaoxingCookieVault(this)
        val db = HomeworkDatabase.getInstance(this)
        val dao = db.dao()
        val http = ChaoxingHttp(cookieProvider = { vault.getCookie() })
        val previewSaver = ChaoxingPreviewImageSaver(
            storageDir = ChaoxingPreviewImageSaver.previewImagesDirectory(this),
            http = http,
            dao = dao,
            webViewFallback = ChaoxingPreviewImageSaver.createAndroidWebViewFallback(
                context = this,
                cookieProvider = { vault.getCookie() },
                http = http
            ),
            bitmapValidator = ChaoxingPreviewImageSaver::defaultAndroidBitmapValidator
        )

        val contextTask = HomeworkTask(
            key = taskKey.ifBlank { "web_${targetUrl.hashCode()}" },
            courseId = courseId,
            courseName = courseName,
            clazzId = "",
            subject = resolvedSubject,
            type = TaskType.WORK,
            title = taskTitle,
            status = TaskStatus.TODO,
            statusText = "",
            url = targetUrl
        )

        setContent {
            val isDark = isSystemInDarkTheme()
            val savedUiStyle = remember { AppUiThemeStore.ensureInitialized(this) }
            val currentUiStyle by AppUiThemeStore.styleState.collectAsState(initial = savedUiStyle)
            val effectiveUiStyle = AppUiThemeStore.resolveEffectiveStyle(currentUiStyle)

            @Composable
            fun WebContent() {
                ChaoxingWebScreen(
                    initialUrl = targetUrl,
                    initialTitle = initialTitle,
                    isDebuggable = isDebuggable,
                    cookieProvider = { vault.getCookie() },
                    http = http,
                    onSyncCookiesFromWebView = {
                        lifecycleScope.launch(Dispatchers.IO) {
                            vault.mergeFromWebViewIfAuthenticated()
                        }
                    },
                    onAttachmentsDiscovered = { discovered ->
                        if (taskKey.isNotBlank() && discovered.isNotEmpty()) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                runCatching {
                                    dao.mergeAttachmentsIfNonEmpty(
                                        discovered.map { it.copy(taskKey = taskKey).toEntity() }
                                    )
                                }
                            }
                        }
                    },
                    contextTask = contextTask,
                    previewSaver = previewSaver,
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

            CompositionLocalProvider(LocalUiThemeStyle provides effectiveUiStyle) {
                MiuixTheme(colors = if (isDark) darkColorScheme() else lightColorScheme()) {
                    if (effectiveUiStyle == AppUiThemeStyle.LIQUID_GLASS) {
                        GlasmioTheme(
                            isDark = isDark,
                            appearance = GlassAppearance(
                                liquidGlassEnabled = true,
                                reduceTransparency = false
                            )
                        ) {
                            GlasmioBackdropHost(
                                sampledColor = GlasmioTheme.colors.groupedBackground,
                                modifier = Modifier.fillMaxSize()
                            ) {
                                WebContent()
                            }
                        }
                    } else {
                        WebContent()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "ChaoxingWebActivity"
        private const val EXTRA_URL = "extra_chaoxing_url"
        private const val EXTRA_TITLE = "extra_chaoxing_title"
        private const val EXTRA_TASK_KEY = "extra_chaoxing_task_key"
        private const val EXTRA_TASK_TITLE = "extra_chaoxing_task_title"
        private const val EXTRA_COURSE_ID = "extra_chaoxing_course_id"
        private const val EXTRA_COURSE_NAME = "extra_chaoxing_course_name"
        private const val EXTRA_SUBJECT_CODE = "extra_chaoxing_subject_code"

        fun open(
            context: Context,
            url: String,
            title: String,
            taskKey: String = "",
            taskTitle: String = title,
            courseId: String = "",
            courseName: String = "",
            subjectCode: String = ""
        ) {
            val intent = Intent(context, ChaoxingWebActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TASK_KEY, taskKey)
                putExtra(EXTRA_TASK_TITLE, taskTitle)
                putExtra(EXTRA_COURSE_ID, courseId)
                putExtra(EXTRA_COURSE_NAME, courseName)
                putExtra(EXTRA_SUBJECT_CODE, subjectCode)
            }
            context.startActivity(intent)
        }

        /**
         * Returns true when [url] targets a Chaoxing attachment preview or embedded document viewer
         * (e.g. `ananas/modules/pub/preview.html?objectid=...`, `ananas/modules/pdf/`, `ananas/modules/doc/`).
         */
        fun isAttachmentPreviewUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.lowercase()
            return lower.contains("/ananas/modules/pub/preview") ||
                lower.contains("/ananas/modules/pdf") ||
                lower.contains("/ananas/modules/doc") ||
                lower.contains("/ananas/modules/ppt") ||
                (lower.contains("chaoxing.com") && lower.contains("objectid=") && lower.contains("preview"))
        }

        /**
         * Parses JSON emitted by the WebView DOM scanner into structured [HomeworkAttachment] items
         * with canonical `https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid=...` URLs.
         */
        fun parseDetectedAttachmentsJson(rawJson: String, taskKey: String): List<HomeworkAttachment> {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("[")) return emptyList()
            val dedup = LinkedHashMap<String, HomeworkAttachment>()
            runCatching {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val oid = obj.optString("objectid").trim()
                    if (oid.isEmpty()) continue
                    val rawName = obj.optString("filename").trim()
                    val rawType = obj.optString("filetype").trim()
                    val previewUrl = ChaoxingDetailParser.buildPreviewUrl(oid)
                    val cleanName = rawName.ifBlank {
                        val suffix = rawType.trimStart('.').takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
                        "作业附件_${oid.take(6)}$suffix"
                    }
                    val fileType = AttachmentFileType.fromFileNameOrMime(cleanName, rawType).let { ft ->
                        if (ft != AttachmentFileType.OTHER || rawType.isBlank()) ft
                        else AttachmentFileType.fromFileNameOrMime("file.${rawType.trimStart('.')}", rawType)
                    }
                    val stableId = ChaoxingDetailParser.stableAttachmentId(oid, previewUrl)
                    val candidate = HomeworkAttachment(
                        id = stableId,
                        taskKey = taskKey,
                        name = cleanName,
                        url = previewUrl,
                        objectId = oid,
                        fileType = fileType,
                        mimeType = rawType.ifBlank { null },
                        source = "webview_dom"
                    )
                    if (!dedup.containsKey(stableId)) {
                        dedup[stableId] = candidate
                    }
                }
            }
            return dedup.values.toList()
        }

        internal val DOM_ATTACH_SCANNER_JS = """
            (function() {
                if (window.__zhixuAttachScannerInstalled) {
                    if (typeof window.__zhixuScanAttachIframes === 'function') {
                        window.__zhixuScanAttachIframes();
                    }
                    return;
                }
                window.__zhixuAttachScannerInstalled = true;
                var lastSig = '';
                function readAttachNodes(doc, out, seen) {
                    if (!doc || !doc.querySelectorAll) return;
                    var nodes = doc.querySelectorAll('iframe.attach-iframe, iframe[module="insertAttach"], iframe[objectid], [data-objectid]');
                    for (var i = 0; i < nodes.length; i++) {
                        var el = nodes[i];
                        var oid = (el.getAttribute('objectid') || el.getAttribute('data-objectid') || '').trim();
                        var fname = (el.getAttribute('filename') || el.getAttribute('data-name') || el.getAttribute('name') || el.getAttribute('title') || '').trim();
                        var ftype = (el.getAttribute('filetype') || el.getAttribute('data-filetype') || el.getAttribute('type') || '').trim();
                        if (!oid) {
                            var rawData = (el.getAttribute('data') || '').trim();
                            if (rawData.indexOf('{') === 0) {
                                try {
                                    var parsed = JSON.parse(rawData);
                                    oid = (parsed.objectid || parsed.objectId || '').trim();
                                    if (!fname) fname = (parsed.name || parsed.filename || '').trim();
                                    if (!ftype) ftype = (parsed.type || '').trim();
                                } catch (e) {}
                            }
                        }
                        if (oid && !seen[oid]) {
                            seen[oid] = true;
                            out.push({ objectid: oid, filename: fname, filetype: ftype });
                        }
                    }
                    var frames = doc.querySelectorAll('iframe');
                    for (var j = 0; j < frames.length; j++) {
                        try {
                            var subDoc = frames[j].contentDocument;
                            if (subDoc) readAttachNodes(subDoc, out, seen);
                        } catch (e) {}
                    }
                }
                function scanNow() {
                    var out = [];
                    var seen = {};
                    readAttachNodes(document, out, seen);
                    var json = JSON.stringify(out);
                    if (out.length > 0 && json !== lastSig) {
                        lastSig = json;
                        if (window.zhixuAttachBridge && typeof window.zhixuAttachBridge.onAttachmentsDetected === 'function') {
                            window.zhixuAttachBridge.onAttachmentsDetected(json);
                        }
                    }
                }
                window.__zhixuScanAttachIframes = scanNow;
                scanNow();
                setTimeout(scanNow, 800);
                setTimeout(scanNow, 2200);
                if (typeof MutationObserver !== 'undefined' && document.body) {
                    var timer = null;
                    var obs = new MutationObserver(function() {
                        if (timer) clearTimeout(timer);
                        timer = setTimeout(scanNow, 400);
                    });
                    obs.observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['objectid', 'filename', 'filetype', 'class'] });
                }
            })();
        """.trimIndent()

        /**
         * Monitors real Chaoxing attachment preview rendering beyond `onPageFinished()`:
         * - Repairs collapsed zero-height viewer `<iframe>` containers so content is never clipped.
         * - Resolves protocol-relative or relative iframe `src` attributes cleanly against `document.baseURI`.
         * - Inspects nested iframe `readyState`, rendered `<img>` and `<canvas>` page counts,
         *   and reports real render progress / error diagnostics back to Android via `zhixuPreviewBridge`.
         * - Provides `window.__zhixuExtractPreviewMedia()` to capture live rendered pages in exact order.
         */
        internal val PREVIEW_RENDER_MONITOR_JS = """
            (function() {
                function ensureViewportAndFrameSizing() {
                    try {
                        var isPreview = location.href.toLowerCase().indexOf('preview') >= 0 ||
                                        location.href.toLowerCase().indexOf('/ananas/modules/') >= 0;
                        if (!isPreview) return;
                        if (!document.getElementById('__zhixu_preview_fix_style')) {
                            var st = document.createElement('style');
                            st.id = '__zhixu_preview_fix_style';
                            st.textContent = 'html, body { width: 100% !important; min-height: 100vh !important; margin: 0; padding: 0; overflow-x: auto; }' +
                                ' iframe { width: 100% !important; min-height: 100vh !important; border: 0 !important; display: block !important; }' +
                                ' img { max-width: 100%; height: auto; }';
                            (document.head || document.documentElement).appendChild(st);
                        }
                        var frames = document.querySelectorAll('iframe');
                        for (var i = 0; i < frames.length; i++) {
                            var f = frames[i];
                            var rawSrc = (f.getAttribute('src') || '').trim();
                            if (rawSrc && rawSrc.indexOf('//') === 0) {
                                f.setAttribute('src', 'https:' + rawSrc);
                            } else if (rawSrc && rawSrc.indexOf('http') !== 0 && rawSrc.indexOf('about:') !== 0 && rawSrc.indexOf('javascript:') !== 0 && rawSrc.indexOf('blob:') !== 0) {
                                try {
                                    var resolved = new URL(rawSrc, document.baseURI).href;
                                    if (resolved !== f.src) f.src = resolved;
                                } catch (e) {}
                            }
                            if (f.clientHeight < 120) {
                                f.style.minHeight = Math.max(window.innerHeight || 720, 720) + 'px';
                                f.style.height = '100vh';
                                f.style.width = '100%';
                            }
                        }
                    } catch (e) {}
                }

                function collectRenderedMedia(doc, imgUrls, canvasDataUrls, stats) {
                    if (!doc) return;
                    try {
                        var imgs = doc.querySelectorAll('img');
                        for (var i = 0; i < imgs.length; i++) {
                            var im = imgs[i];
                            var w = im.naturalWidth || im.clientWidth || 0;
                            var h = im.naturalHeight || im.clientHeight || 0;
                            var s = im.currentSrc || im.src || im.getAttribute('data-original') || im.getAttribute('data-src') || '';
                            if (s && s.indexOf('data:image/gif;base64,R0lGODlhAQAB') !== 0) {
                                try { s = new URL(s, doc.baseURI).href; } catch (e) {}
                                if (s.indexOf('http') === 0 && im.complete && w >= 120 && h >= 120) {
                                    if (imgUrls.indexOf(s) < 0) imgUrls.push(s);
                                }
                            }
                        }
                        var canvases = doc.querySelectorAll('canvas');
                        for (var j = 0; j < canvases.length; j++) {
                            var c = canvases[j];
                            if (c.width >= 120 && c.height >= 120) {
                                stats.canvasCount++;
                                try {
                                    var durl = c.toDataURL('image/png');
                                    if (durl && durl.length > 200) canvasDataUrls.push(durl);
                                } catch (e) {}
                            }
                        }
                        var frames = doc.querySelectorAll('iframe');
                        stats.iframeCount += frames.length;
                        for (var k = 0; k < frames.length; k++) {
                            var fr = frames[k];
                            try {
                                var subDoc = fr.contentDocument;
                                if (subDoc) {
                                    if (subDoc.readyState === 'complete') stats.iframeReadyCount++;
                                    collectRenderedMedia(subDoc, imgUrls, canvasDataUrls, stats);
                                } else {
                                    stats.crossOriginFrames++;
                                }
                            } catch (e) {
                                stats.crossOriginFrames++;
                            }
                        }
                    } catch (e) {}
                }

                window.__zhixuExtractPreviewMedia = function() {
                    var imgs = [];
                    var canvases = [];
                    var stats = { iframeCount: 0, iframeReadyCount: 0, crossOriginFrames: 0, canvasCount: 0 };
                    collectRenderedMedia(document, imgs, canvases, stats);
                    return JSON.stringify({ imgs: imgs, canvases: canvases, stats: stats });
                };

                function reportStatus(attempt) {
                    ensureViewportAndFrameSizing();
                    var imgs = [];
                    var canvases = [];
                    var stats = { iframeCount: 0, iframeReadyCount: 0, crossOriginFrames: 0, canvasCount: 0 };
                    collectRenderedMedia(document, imgs, canvases, stats);
                    var bodyText = ((document.body && document.body.innerText) || '').trim().slice(0, 300);
                    var authHint = location.href.toLowerCase().indexOf('passport2.chaoxing.com/login') >= 0 ||
                                   bodyText.indexOf('请登录') >= 0 || bodyText.indexOf('无权查看') >= 0;
                    var convertingHint = bodyText.indexOf('转码中') >= 0 || bodyText.indexOf('正在转换') >= 0;
                    var totalMedia = imgs.length + stats.canvasCount;
                    var state = 'loading';
                    if (authHint) {
                        state = 'auth_required';
                    } else if (convertingHint) {
                        state = 'converting';
                    } else if (totalMedia > 0 || (stats.crossOriginFrames > 0 && attempt >= 2) || (bodyText.length > 80 && attempt >= 2)) {
                        state = 'ready';
                    } else if (attempt >= 8) {
                        state = 'empty';
                    }
                    if (window.zhixuPreviewBridge && typeof window.zhixuPreviewBridge.onPreviewStatus === 'function') {
                        window.zhixuPreviewBridge.onPreviewStatus(JSON.stringify({
                            state: state,
                            imgCount: imgs.length,
                            canvasCount: stats.canvasCount,
                            iframeCount: stats.iframeCount,
                            iframeReadyCount: stats.iframeReadyCount,
                            crossOriginFrames: stats.crossOriginFrames,
                            hintText: bodyText.slice(0, 120)
                        }));
                    }
                    if (state === 'loading' && attempt < 10) {
                        setTimeout(function() { reportStatus(attempt + 1); }, 750);
                    }
                }

                ensureViewportAndFrameSizing();
                reportStatus(0);
            })();
        """.trimIndent()
    }
}

private data class WebAttachmentSaveUi(
    val state: AttachmentDownloadState = AttachmentDownloadState.IDLE,
    val statusText: String = "",
    val savedFiles: List<LocalSavedFile> = emptyList()
)

private data class WebPreviewRenderStatus(
    val state: String = "loading", // loading | ready | converting | auth_required | empty | error
    val mediaCount: Int = 0,
    val iframeCount: Int = 0,
    val message: String = ""
)

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun ChaoxingWebScreen(
    initialUrl: String,
    initialTitle: String,
    isDebuggable: Boolean,
    cookieProvider: () -> String,
    http: ChaoxingHttp,
    onSyncCookiesFromWebView: () -> Unit,
    onAttachmentsDiscovered: (List<HomeworkAttachment>) -> Unit,
    contextTask: HomeworkTask,
    previewSaver: ChaoxingPreviewImageSaver,
    onBack: () -> Unit,
    onOpenExternal: (String) -> Unit,
    onShowFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageTitle by remember { mutableStateOf(initialTitle) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var detectedAttachments by remember { mutableStateOf<List<HomeworkAttachment>>(emptyList()) }
    var attachPanelExpanded by remember { mutableStateOf(true) }
    var saveStates by remember { mutableStateOf<Map<String, WebAttachmentSaveUi>>(emptyMap()) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var renderStatus by remember { mutableStateOf(WebPreviewRenderStatus()) }

    val isPreviewPage = ChaoxingWebActivity.isAttachmentPreviewUrl(currentUrl)
    val directPreviewAttachment = remember(currentUrl, initialTitle, contextTask.key) {
        if (!isPreviewPage) return@remember null
        val oid = ChaoxingDetailParser.extractObjectIdFromUrl(currentUrl)
        val stableId = ChaoxingDetailParser.stableAttachmentId(oid, currentUrl)
        val fileName = initialTitle.takeIf { it.isNotBlank() && it != "学习通" }
            ?: oid?.let { "作业附件_${it.take(6)}" }
            ?: "作业附件"
        HomeworkAttachment(
            id = stableId,
            taskKey = contextTask.key,
            name = fileName,
            url = if (!oid.isNullOrBlank()) ChaoxingDetailParser.buildPreviewUrl(oid) else currentUrl,
            objectId = oid,
            fileType = AttachmentFileType.fromFileNameOrMime(fileName),
            source = "preview_page"
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { webViewRef?.destroy() }
        }
    }

    BackHandler(enabled = true) {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
        }
    }

    fun applyUaAndLoad(wv: WebView, target: String, forceCookieSync: Boolean = true) {
        previewError = null
        renderStatus = WebPreviewRenderStatus(state = "loading", message = "正在加载预览内容…")
        val wantDesktop = ChaoxingWebActivity.isAttachmentPreviewUrl(target)
        wv.settings.userAgentString = if (wantDesktop) ChaoxingHttp.DESKTOP_UA else ChaoxingHttp.MOBILE_UA
        val cookie = cookieProvider()
        val headers = if (ChaoxingCookieVault.isChaoxingUrl(target)) {
            mapOf("Referer" to "${ChaoxingParsers.MOOC_WEB_BASE}/")
        } else {
            emptyMap()
        }
        if (forceCookieSync && ChaoxingCookieVault.isChaoxingUrl(target) && cookie.isNotBlank()) {
            ChaoxingCookieVault.injectIntoWebViewAndThen(wv, cookie, target) {
                if (headers.isNotEmpty()) wv.loadUrl(target, headers) else wv.loadUrl(target)
            }
        } else {
            if (headers.isNotEmpty()) wv.loadUrl(target, headers) else wv.loadUrl(target)
        }
    }

    suspend fun extractLiveMediaFromActiveWebView(wv: WebView, refererUrl: String): List<ValidatedImagePayload> {
        val rawJs = withTimeoutOrNull(4_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { cont ->
                    wv.evaluateJavascript(
                        "(function(){ return typeof window.__zhixuExtractPreviewMedia === 'function' ? window.__zhixuExtractPreviewMedia() : ''; })()"
                    ) { result ->
                        if (cont.isActive) cont.resume(result)
                    }
                }
            }
        } ?: return emptyList()

        return withContext(Dispatchers.IO) {
            val out = mutableListOf<ValidatedImagePayload>()
            runCatching {
                val unquoted = if (rawJs.startsWith("\"") && rawJs.endsWith("\"")) {
                    JSONArray("[$rawJs]").getString(0)
                } else {
                    rawJs
                }
                if (unquoted.isBlank() || !unquoted.startsWith("{")) return@runCatching
                val obj = JSONObject(unquoted)
                val canvases = obj.optJSONArray("canvases")
                if (canvases != null) {
                    for (i in 0 until canvases.length().coerceAtMost(ChaoxingPreviewImageSaver.MAX_PREVIEW_PAGES)) {
                        val b64 = canvases.optString(i).substringAfter("base64,", "")
                        if (b64.isNotBlank()) {
                            val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: continue
                            previewSaver.validateImageBytes(bytes, "image/png")?.let { out.add(it) }
                        }
                    }
                }
                if (out.isEmpty()) {
                    val imgs = obj.optJSONArray("imgs")
                    if (imgs != null) {
                        for (i in 0 until imgs.length().coerceAtMost(ChaoxingPreviewImageSaver.MAX_PREVIEW_PAGES)) {
                            val u = imgs.optString(i).trim()
                            if (u.startsWith("http")) {
                                val bytes = http.getBytes(u, referer = refererUrl) ?: continue
                                previewSaver.validateImageBytes(bytes, null)?.let { out.add(it) }
                            }
                        }
                    }
                }
            }
            out
        }
    }

    fun triggerSavePreview(att: HomeworkAttachment, useActiveWebView: Boolean = false) {
        val cur = saveStates[att.id]
        if (cur?.state == AttachmentDownloadState.QUEUED || cur?.state == AttachmentDownloadState.DOWNLOADING) {
            return
        }
        saveStates = saveStates + (att.id to WebAttachmentSaveUi(AttachmentDownloadState.DOWNLOADING, "正在获取预览图…"))
        scope.launch {
            val liveCaptured = if (useActiveWebView && webViewRef != null) {
                extractLiveMediaFromActiveWebView(webViewRef!!, currentUrl)
            } else {
                emptyList()
            }
            val outcome = previewSaver.savePreviewImages(
                task = contextTask,
                attachment = att,
                preCapturedImages = liveCaptured,
                onProgress = { stage, _, _ ->
                    saveStates = saveStates + (att.id to WebAttachmentSaveUi(AttachmentDownloadState.DOWNLOADING, stage))
                }
            )
            when (outcome) {
                is PreviewImageSaveOutcome.Saved -> {
                    val count = outcome.files.size
                    val msg = if (outcome.alreadyExisted) {
                        "已保存在作业合集（共 $count 页）"
                    } else if (count > 1) {
                        "已保存全部 $count 页预览图至作业合集"
                    } else {
                        "已保存预览图至作业合集"
                    }
                    saveStates = saveStates + (
                        att.id to WebAttachmentSaveUi(
                            state = if (outcome.alreadyExisted) AttachmentDownloadState.ALREADY_EXISTS else AttachmentDownloadState.COMPLETED,
                            statusText = msg,
                            savedFiles = outcome.files
                        )
                    )
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                is PreviewImageSaveOutcome.AuthRequired -> {
                    saveStates = saveStates + (att.id to WebAttachmentSaveUi(AttachmentDownloadState.FAILED, outcome.message))
                    Toast.makeText(context, outcome.message, Toast.LENGTH_SHORT).show()
                }
                is PreviewImageSaveOutcome.Failed -> {
                    saveStates = saveStates + (att.id to WebAttachmentSaveUi(AttachmentDownloadState.FAILED, outcome.message))
                }
                PreviewImageSaveOutcome.Cancelled -> {
                    saveStates = saveStates + (att.id to WebAttachmentSaveUi(AttachmentDownloadState.IDLE, ""))
                }
            }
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
                onClick = {
                    val wv = webViewRef ?: return@IconButton
                    applyUaAndLoad(wv, currentUrl, forceCookieSync = true)
                },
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

        // Non-blocking error banner with exact failure reason + one-tap retry
        if (!previewError.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MiuixTheme.colorScheme.error.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = previewError.orEmpty(),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(
                    text = "重试",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = {
                        val wv = webViewRef ?: return@TextButton
                        applyUaAndLoad(wv, currentUrl, forceCookieSync = true)
                    }
                )
            }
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
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        loadsImagesAutomatically = true
                        blockNetworkImage = false
                        setSupportMultipleWindows(true)
                        javaScriptCanOpenWindowsAutomatically = true
                        allowFileAccess = false
                        allowContentAccess = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        userAgentString = if (ChaoxingWebActivity.isAttachmentPreviewUrl(initialUrl)) {
                            ChaoxingHttp.DESKTOP_UA
                        } else {
                            ChaoxingHttp.MOBILE_UA
                        }
                    }
                    runCatching {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                    }

                    // Minimal jsBridge shim so Chaoxing H5 entry buttons navigate inside WebView
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun postNotification(name: String?, param: String?) {
                                val url = Regex("""https?://[^\s"']+""").find(param.orEmpty())?.value
                                if (!url.isNullOrBlank()) {
                                    post { applyUaAndLoad(this@apply, url, forceCookieSync = true) }
                                }
                            }
                        },
                        "jsBridge"
                    )

                    // DOM attach-iframe bridge
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onAttachmentsDetected(rawJson: String?) {
                                val parsed = ChaoxingWebActivity.parseDetectedAttachmentsJson(
                                    rawJson.orEmpty(),
                                    contextTask.key
                                )
                                if (parsed.isNotEmpty()) {
                                    post {
                                        val merged = LinkedHashMap<String, HomeworkAttachment>()
                                        detectedAttachments.forEach { merged[it.id] = it }
                                        parsed.forEach { merged[it.id] = it }
                                        detectedAttachments = merged.values.toList()
                                        onAttachmentsDiscovered(parsed)
                                    }
                                }
                            }
                        },
                        "zhixuAttachBridge"
                    )

                    // Live preview iframe readiness bridge
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onPreviewStatus(rawJson: String?) {
                                runCatching {
                                    val obj = JSONObject(rawJson.orEmpty())
                                    val st = obj.optString("state", "loading")
                                    val imgs = obj.optInt("imgCount", 0)
                                    val canvases = obj.optInt("canvasCount", 0)
                                    val iframes = obj.optInt("iframeCount", 0)
                                    val hint = obj.optString("hintText", "")
                                    post {
                                        renderStatus = WebPreviewRenderStatus(
                                            state = st,
                                            mediaCount = imgs + canvases,
                                            iframeCount = iframes,
                                            message = when (st) {
                                                "ready" -> if (imgs + canvases > 0) {
                                                    "预览内容已渲染（检测到 ${imgs + canvases} 页）"
                                                } else {
                                                    "预览页面已加载"
                                                }
                                                "converting" -> "学习通服务器正在转码该文档，请稍后重试"
                                                "auth_required" -> "当前登录态无效或无权查看该附件，请重新登录学习通"
                                                "empty" -> "预览 iframe 未返回可见内容，可点击刷新或使用外部浏览器查看"
                                                else -> "正在加载内嵌预览内容…"
                                            }
                                        )
                                        if (st == "auth_required") {
                                            previewError = "学习通登录已过期或无权限查看该附件（${hint.take(40)}）"
                                        } else if (st == "empty" && previewError == null) {
                                            previewError = "附件预览 iframe 内容为空或加载超时，请点击重试"
                                        } else if (st == "ready" && previewError?.contains("iframe") == true) {
                                            previewError = null
                                        }
                                    }
                                }
                            }
                        },
                        "zhixuPreviewBridge"
                    )

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val u = request?.url?.toString().orEmpty()
                            if (u.startsWith("about:") || u.startsWith("blob:") || u.startsWith("data:")) {
                                return false
                            }
                            if (u.startsWith("http://") || u.startsWith("https://")) {
                                val isMainFrame = request?.isForMainFrame != false
                                if (isMainFrame) {
                                    currentUrl = u
                                    val wantDesktop = ChaoxingWebActivity.isAttachmentPreviewUrl(u)
                                    view?.settings?.userAgentString = if (wantDesktop) {
                                        ChaoxingHttp.DESKTOP_UA
                                    } else {
                                        ChaoxingHttp.MOBILE_UA
                                    }
                                    if (ChaoxingCookieVault.isChaoxingUrl(u) && view != null) {
                                        view.loadUrl(u, mapOf("Referer" to "${ChaoxingParsers.MOOC_WEB_BASE}/"))
                                        return true
                                    }
                                }
                                return false
                            }
                            // Ignore native app schemes (e.g. chaoxing://, cx://) so viewer stays in WebView
                            return true
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank()) currentUrl = url
                            view?.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }?.let {
                                pageTitle = it
                            }
                            if (ChaoxingCookieVault.isChaoxingUrl(url)) {
                                onSyncCookiesFromWebView()
                                view?.evaluateJavascript(ChaoxingWebActivity.DOM_ATTACH_SCANNER_JS, null)
                                if (ChaoxingWebActivity.isAttachmentPreviewUrl(url)) {
                                    view?.evaluateJavascript(ChaoxingWebActivity.PREVIEW_RENDER_MONITOR_JS, null)
                                }
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            val reqUrl = request?.url?.toString().orEmpty()
                            val isMain = request?.isForMainFrame == true
                            val isPreviewSub = reqUrl.contains("/ananas/", ignoreCase = true) ||
                                reqUrl.contains("preview", ignoreCase = true)
                            if (isMain || isPreviewSub) {
                                val desc = error?.description?.toString().orEmpty().ifBlank { "网络加载失败" }
                                val code = error?.errorCode ?: -1
                                previewError = "预览页面加载失败（$code：$desc）"
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?
                        ) {
                            val status = errorResponse?.statusCode ?: return
                            if (status < 400) return
                            val reqUrl = request?.url?.toString().orEmpty()
                            val isMain = request?.isForMainFrame == true
                            val isPreviewApi = reqUrl.contains("/ananas/status/", ignoreCase = true) ||
                                reqUrl.contains("/ananas/modules/", ignoreCase = true)
                            if (isMain || isPreviewApi) {
                                previewError = when (status) {
                                    401, 403 -> "无权访问附件预览（HTTP $status），请确认学习通登录态有效"
                                    404 -> "附件预览资源不存在（HTTP 404）"
                                    else -> "附件预览服务端返回异常（HTTP $status）"
                                }
                            }
                        }

                        override fun onReceivedSslError(
                            view: WebView?,
                            handler: SslErrorHandler?,
                            error: SslError?
                        ) {
                            // Strictly refuse insecure SSL bypass; cancel and report clear diagnostic
                            handler?.cancel()
                            val primary = error?.primaryError ?: -1
                            previewError = "HTTPS 证书校验失败（SSL 错误码 $primary），已中止不安全连接"
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                detail?.didCrash() == true
                            } else {
                                true
                            }
                            previewError = if (crashed) "WebView 渲染进程异常退出，请点击重试" else "系统回收了 WebView 渲染进程，请点击重试"
                            return true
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

                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            if (isDebuggable && consoleMessage != null &&
                                consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR
                            ) {
                                Log.w(
                                    "ChaoxingWebActivity",
                                    "WebView JS error line ${consoleMessage.lineNumber()}: ${consoleMessage.message().take(200)}"
                                )
                            }
                            return super.onConsoleMessage(consoleMessage)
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
                                        if (view != null) applyUaAndLoad(view, next, forceCookieSync = true)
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

                    webViewRef = this
                    applyUaAndLoad(this, initialUrl, forceCookieSync = true)
                }
            }
        )

        // Direct attachment preview action bar when opened directly on `preview.html?objectid=...`
        if (directPreviewAttachment != null && detectedAttachments.isEmpty()) {
            val ui = saveStates[directPreviewAttachment.id] ?: WebAttachmentSaveUi()
            val isBusy = ui.state == AttachmentDownloadState.DOWNLOADING ||
                ui.state == AttachmentDownloadState.QUEUED
            val isSaved = ui.state == AttachmentDownloadState.COMPLETED ||
                ui.state == AttachmentDownloadState.ALREADY_EXISTS
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = directPreviewAttachment.name,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = ui.statusText.ifBlank { renderStatus.message.ifBlank { "附件在线预览" } }
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = when {
                            ui.state == AttachmentDownloadState.FAILED -> MiuixTheme.colorScheme.error
                            isSaved -> androidx.compose.ui.graphics.Color(0xFF1FA64C)
                            else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C).copy(alpha = 0.16f)
                            else MiuixTheme.colorScheme.primary
                        )
                        .clickable(enabled = !isBusy) {
                            if (isSaved && ui.savedFiles.isNotEmpty()) {
                                LocalFileOpener.open(context, ui.savedFiles.first())
                            } else {
                                triggerSavePreview(directPreviewAttachment, useActiveWebView = true)
                            }
                        }
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (isSaved) Icons.Rounded.CheckCircle else Icons.Rounded.Image,
                        contentDescription = null,
                        tint = if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C)
                        else MiuixTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = when {
                            isBusy -> "保存中…"
                            isSaved -> "已保存"
                            ui.state == AttachmentDownloadState.FAILED -> "重试保存"
                            else -> "保存预览图"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C)
                        else MiuixTheme.colorScheme.onPrimary
                    )
                }
            }
        }

        // Detected `attach-iframe` Bottom Attachment Bar (supports multiple attachments + Save Preview Image)
        if (detectedAttachments.isNotEmpty()) {
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { attachPanelExpanded = !attachPanelExpanded },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AttachFile,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "检测到作业附件（${detectedAttachments.size}）",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface
                        )
                    }
                    Icon(
                        imageVector = if (attachPanelExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = if (attachPanelExpanded) "收起附件栏" else "展开附件栏",
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                AnimatedVisibility(visible = attachPanelExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        detectedAttachments.forEach { att ->
                            val ui = saveStates[att.id] ?: WebAttachmentSaveUi()
                            val isBusy = ui.state == AttachmentDownloadState.DOWNLOADING ||
                                ui.state == AttachmentDownloadState.QUEUED
                            val isSaved = ui.state == AttachmentDownloadState.COMPLETED ||
                                ui.state == AttachmentDownloadState.ALREADY_EXISTS

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(MiuixTheme.colorScheme.surface)
                                    .border(0.75.dp, MiuixTheme.colorScheme.dividerLine, RoundedCornerShape(9.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = att.name,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = listOfNotNull(
                                                att.fileType.badge,
                                                ui.statusText.takeIf { it.isNotBlank() }
                                            ).joinToString(" · "),
                                            fontSize = 10.5.sp,
                                            color = when (ui.state) {
                                                AttachmentDownloadState.FAILED -> MiuixTheme.colorScheme.error
                                                AttachmentDownloadState.COMPLETED, AttachmentDownloadState.ALREADY_EXISTS ->
                                                    androidx.compose.ui.graphics.Color(0xFF1FA64C)
                                                else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(MiuixTheme.colorScheme.secondaryContainer)
                                                .clickable {
                                                    val wv = webViewRef ?: return@clickable
                                                    pageTitle = att.name
                                                    applyUaAndLoad(wv, att.url, forceCookieSync = true)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Visibility,
                                                contentDescription = "在线预览",
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = "预览",
                                                fontSize = 11.sp,
                                                color = MiuixTheme.colorScheme.onSurface
                                            )
                                        }

                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(
                                                    if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C).copy(alpha = 0.16f)
                                                    else MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                                                )
                                                .clickable(enabled = !isBusy) {
                                                    if (isSaved && ui.savedFiles.isNotEmpty()) {
                                                        LocalFileOpener.open(context, ui.savedFiles.first()).onFailure { err ->
                                                            Toast.makeText(
                                                                context,
                                                                err.message ?: "无法打开预览图",
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                    } else {
                                                        triggerSavePreview(att, useActiveWebView = false)
                                                    }
                                                }
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (isSaved) Icons.Rounded.CheckCircle else Icons.Rounded.Image,
                                                contentDescription = "保存预览图",
                                                tint = if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C)
                                                else MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = when {
                                                    isBusy -> "保存中…"
                                                    isSaved -> "查看预览图"
                                                    ui.state == AttachmentDownloadState.FAILED -> "重试保存"
                                                    else -> "保存预览图"
                                                },
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isSaved) androidx.compose.ui.graphics.Color(0xFF1FA64C)
                                                else MiuixTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
