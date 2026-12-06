package com.zhixu.app.feature.homework

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.LocalSavedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * Authenticated Chaoxing image cache & loader using [ChaoxingHttp] (carries session Cookie + Referer)
 * so protected stem & option graphics decode off the main thread cleanly without external image libraries.
 */
class ChaoxingImageLoader(private val http: ChaoxingHttp) {
    private val cache = object : LruCache<String, ImageBitmap>(48) {}

    suspend fun load(url: String): ImageBitmap? {
        cache.get(url)?.let { return it }
        val bytes = http.getBytes(url) ?: return null
        val decoded = decodeSampledBitmap(bytes, maxDimLimit = 1440)
        if (decoded != null) {
            cache.put(url, decoded)
        }
        return decoded
    }

    suspend fun loadLocalFile(path: String, maxDimLimit: Int = 720): ImageBitmap? {
        val key = "local:$path:$maxDimLimit"
        cache.get(key)?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            val f = File(path)
            if (!f.exists()) return@withContext null
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, opts)
                val maxDim = maxOf(opts.outWidth, opts.outHeight)
                var sample = 1
                while (maxDim / sample > maxDimLimit) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(f.absolutePath, decodeOpts)?.asImageBitmap()
            }.getOrNull()
        }
        if (decoded != null) {
            cache.put(key, decoded)
        }
        return decoded
    }

    suspend fun loadContentUri(context: Context, uriString: String, maxDimLimit: Int = 720): ImageBitmap? {
        if (uriString.isBlank()) return null
        val key = "uri:$uriString:$maxDimLimit"
        cache.get(key)?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(uriString)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
                val maxDim = maxOf(opts.outWidth, opts.outHeight)
                var sample = 1
                while (maxDim / sample > maxDimLimit) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
                }
            }.getOrNull()
        }
        if (decoded != null) {
            cache.put(key, decoded)
        }
        return decoded
    }

    suspend fun loadSavedFile(context: Context, savedFile: LocalSavedFile, maxDimLimit: Int = 720): ImageBitmap? {
        return if (savedFile.contentUri.isNotBlank()) {
            loadContentUri(context, savedFile.contentUri, maxDimLimit)
        } else if (savedFile.localPath.isNotBlank()) {
            loadLocalFile(savedFile.localPath, maxDimLimit)
        } else {
            null
        }
    }

    private suspend fun decodeSampledBitmap(bytes: ByteArray, maxDimLimit: Int): ImageBitmap? =
        withContext(Dispatchers.Default) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@runCatching null
                val maxDim = maxOf(opts.outWidth, opts.outHeight)
                var sample = 1
                while (maxDim / sample > maxDimLimit) sample *= 2
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
            }.getOrNull()
        }
}

/**
 * Renders a question stem or option image with [ContentScale.Fit], preserving original aspect ratio
 * without stretching or cropping, adapting smoothly to container width, and displaying a clean
 * placeholder state on loading or error (never leaking raw URLs or HTML tags).
 */
@Composable
fun ChaoxingQuestionImage(
    url: String,
    loader: ChaoxingImageLoader?,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 240.dp,
    contentDescription: String = "题目配图"
) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(url) { mutableStateOf(false) }

    LaunchedEffect(url, loader) {
        if (loader == null) {
            failed = true
            return@LaunchedEffect
        }
        failed = false
        val result = loader.load(url)
        bitmap = result
        if (result == null) failed = true
    }

    val loaded = bitmap
    when {
        loaded != null -> {
            val ratio = (loaded.width.toFloat() / loaded.height.toFloat().coerceAtLeast(1f))
                .coerceIn(0.35f, 4.5f)
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.25f))
                    .padding(4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Image(
                    bitmap = loaded,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 32.dp, max = maxHeight)
                        .aspectRatio(ratio, matchHeightConstraintsFirst = false)
                )
            }
        }
        failed -> {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f))
                    .border(
                        0.75.dp,
                        MiuixTheme.colorScheme.dividerLine,
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = "图片加载失败，可前往学习通原页面查看",
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
        else -> {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.30f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "正在加载图片…",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }
    }
}

@Composable
fun LocalFileImageThumbnail(
    localPath: String,
    loader: ChaoxingImageLoader,
    size: Dp = 40.dp,
    modifier: Modifier = Modifier,
    contentUri: String = ""
) {
    val context = LocalContext.current
    var bitmap by remember(localPath, contentUri) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(localPath, contentUri) {
        bitmap = if (contentUri.isNotBlank()) {
            loader.loadContentUri(context, contentUri, maxDimLimit = 360)
        } else {
            loader.loadLocalFile(localPath, maxDimLimit = 360)
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = "本地图片缩略图",
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(8.dp))
        )
    }
}
