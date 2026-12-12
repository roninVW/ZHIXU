package com.zhixu.app.feature.schedule.components

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.GifBox
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhixu.app.core.LocalAppState
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.data.schedule.background.AdaptiveBlockTextStyle
import com.zhixu.app.data.schedule.background.CourseBackgroundCropParams
import com.zhixu.app.data.schedule.background.CourseBackgroundEdgeBlurEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundFillMode
import com.zhixu.app.data.schedule.background.CourseBackgroundGifEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundImageStore
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBackgroundRepository
import com.zhixu.app.data.schedule.background.CourseBackgroundScope
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.data.schedule.background.CourseBlockGifBackdrop
import com.zhixu.app.data.schedule.background.DecodedGifAsset
import com.zhixu.app.data.schedule.background.ExtendedBlurBackdrop
import com.zhixu.app.data.schedule.background.GifPreviewDraft
import com.zhixu.app.feature.schedule.model.CourseColorStyle
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.model.ScheduleEventType
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfig
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetSettings
import com.zhixu.app.feature.schedule.widget.WidgetCourseVisualStatus
import com.zhixu.app.feature.schedule.widget.WidgetTextScrimMode
import com.zhixu.app.navigation.PageMotionController
import com.zhixu.app.ui.components.MiuixHalfSheet
import com.zhixu.app.ui.components.MiuixHalfSheetDefaults
import com.zhixu.app.ui.miuix.MiuixTagBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Estimates realistic width/height aspect ratio for a course block on the weekly schedule grid so
 * both the live preview and inline image cropper frame images without stretching.
 */
fun estimateCourseBlockAspectRatio(
    course: CourseItem,
    timeConfig: ScheduleTimeConfigState
): Float {
    val spanSections = if (course.startSection != null && course.endSection != null) {
        (course.endSection - course.startSection + 1).coerceAtLeast(1)
    } else {
        val mins = course.durationMinutes(timeConfig)
        ((mins + 25) / 50).coerceIn(1, 4)
    }
    return when (spanSections) {
        1 -> 0.88f
        2 -> 0.56f
        3 -> 0.42f
        else -> 0.36f
    }
}

/**
 * Pure helper computing the exact set of course block `instanceKey`s whose visual background
 * actually changed on Save (supporting Solid, Image, and Restore Default across both Instance and
 * Group scopes), along with their pre-save cached snapshots for the 3-phase 20px blur crossfade.
 */
fun buildBackgroundTransitionEvent(
    eventId: Long,
    editedCourse: CourseItem,
    applyScope: CourseBackgroundScope,
    targetMode: CourseBackgroundMode,
    targetSolidHex: String?,
    isNewCroppedImage: Boolean,
    reusedImageFileName: String?,
    allCourses: List<CourseItem>,
    previousBackgrounds: Map<String, CourseBlockBackground>,
    resolveDefaultFill: (CourseItem) -> Color,
    subjectOverrides: Map<String, String> = emptyMap()
): CourseBackgroundTransitionEvent? {
    val editedInstKey = CourseBackgroundIdentity.instanceKey(editedCourse)
    val editedGrpKey = CourseBackgroundIdentity.groupKey(editedCourse)
    val editedSubjKey = CourseBackgroundIdentity.subjectKey(editedCourse, subjectOverrides)

    val candidateCourses = when (applyScope) {
        CourseBackgroundScope.INSTANCE -> listOf(editedCourse)
        CourseBackgroundScope.GROUP -> {
            val matches = allCourses
                .filter { CourseBackgroundIdentity.groupKey(it) == editedGrpKey }
                .sortedWith(compareBy<CourseItem> { it.dayOfWeek }.thenBy { it.startMinute })
            if (matches.any { CourseBackgroundIdentity.instanceKey(it) == editedInstKey }) matches else matches + editedCourse
        }
        CourseBackgroundScope.SUBJECT -> {
            val matches = allCourses
                .filter { CourseBackgroundIdentity.subjectKey(it, subjectOverrides) == editedSubjKey }
                .sortedWith(compareBy<CourseItem> { it.dayOfWeek }.thenBy { it.startMinute })
            if (matches.any { CourseBackgroundIdentity.instanceKey(it) == editedInstKey }) matches else matches + editedCourse
        }
    }

    val affectedKeys = LinkedHashSet<String>()
    val staggerOrder = LinkedHashMap<String, Int>()
    val previousSnapshots = LinkedHashMap<String, PreviousBlockBackgroundSnapshot>()
    val normalizedTargetHex = CoursePalette.normalizeHex(targetSolidHex)

    for (c in candidateCourses) {
        val ik = CourseBackgroundIdentity.instanceKey(c)
        val prevResolved = CourseBackgroundIdentity.resolve(c, previousBackgrounds, subjectOverrides)

        // When saving GROUP scope, other blocks keeping their own INSTANCE override stay untouched
        if (applyScope == CourseBackgroundScope.GROUP && ik != editedInstKey && prevResolved.instanceConfig != null) {
            continue
        }
        // When saving SUBJECT scope, other blocks keeping their own INSTANCE or GROUP override stay untouched
        if (applyScope == CourseBackgroundScope.SUBJECT && ik != editedInstKey &&
            (prevResolved.instanceConfig != null || prevResolved.groupConfig != null)
        ) {
            continue
        }

        val prevEff = prevResolved.effectiveConfig
        val actuallyChanged = when (targetMode) {
            CourseBackgroundMode.DEFAULT -> prevEff != null
            CourseBackgroundMode.SOLID ->
                prevEff == null ||
                    prevEff.mode != CourseBackgroundMode.SOLID ||
                    !CoursePalette.normalizeHex(prevEff.colorHex).equals(normalizedTargetHex, ignoreCase = true)
            CourseBackgroundMode.IMAGE ->
                isNewCroppedImage ||
                    prevEff == null ||
                    prevEff.mode != CourseBackgroundMode.IMAGE ||
                    prevEff.imageFileName != reusedImageFileName
            CourseBackgroundMode.GIF ->
                isNewCroppedImage ||
                    prevEff == null ||
                    prevEff.mode != CourseBackgroundMode.GIF ||
                    prevEff.imageFileName != reusedImageFileName
        }
        if (!actuallyChanged) continue

        val prevSolid = when {
            prevEff?.mode == CourseBackgroundMode.SOLID ->
                CourseBackgroundMath.parseHexToArgb(prevEff.colorHex)?.let { Color(it) }
                    ?: resolveDefaultFill(c)
            else -> resolveDefaultFill(c)
        }
        val prevImg = when (prevEff?.mode) {
            CourseBackgroundMode.IMAGE -> CourseBackgroundImageStore.getCachedForConfig(prevEff)
            CourseBackgroundMode.GIF -> CourseBackgroundGifEngine.getCachedFirstFrame(prevEff.imageFileName)
            else -> null
        }
        val prevImgStyle = if ((prevEff?.mode == CourseBackgroundMode.IMAGE || prevEff?.mode == CourseBackgroundMode.GIF) && prevImg != null) {
            CourseBackgroundMath.adaptiveTextStyleForImage(
                meanLuminance = prevEff.imageLuminance,
                isHighVariance = prevEff.imageHighVariance
            )
        } else {
            null
        }

        staggerOrder[ik] = affectedKeys.size
        affectedKeys.add(ik)
        previousSnapshots[ik] = PreviousBlockBackgroundSnapshot(
            solidColor = prevSolid,
            imageBitmap = prevImg,
            imageAdaptiveStyle = prevImgStyle
        )
    }

    if (affectedKeys.isEmpty()) return null
    return CourseBackgroundTransitionEvent(
        eventId = eventId,
        affectedInstanceKeys = affectedKeys,
        staggerOrderByInstanceKey = staggerOrder,
        previousByInstanceKey = previousSnapshots
    )
}

/**
 * All-in-one single-course background customization MIUIX Half-Sheet:
 * - Real-time course block preview with progressive Gaussian blur text zone & WCAG contrast ink.
 * - Background type tabs (`纯色` / `图片`) + single dedicated 「恢复默认」 button in config bar.
 * - Circular HSV color wheel + brightness gradient bar + quick color swatches.
 * - System gallery picker + inline aspect-ratio interactive image cropper with continuous free
 *   rotation (two-finger twist + precision rotation dial across `-180°..+180°`), pinch zoom, and
 *   drag pan — zero black corners at any angle, zero standalone zoom slider.
 * - Preserves project's nonlinear directional transitions (`PageMotionController.NaturalTrackEasing`
 *   + elastic spring size/depth morphing) across config, mode, and crop views.
 * - Emits a one-shot [CourseBackgroundTransitionEvent] for BOTH solid and image saves so only
 *   actually changed course blocks play the 3-phase 20px Gaussian blur crossfade transition.
 */
@Composable
fun CourseBackgroundConfigSheet(
    course: CourseItem?,
    allCourses: List<CourseItem>,
    timeConfig: ScheduleTimeConfigState,
    defaultResolvedHex: String?,
    resolveDefaultFillForCourse: (CourseItem) -> Color,
    backgroundsMap: Map<String, CourseBlockBackground>,
    subjectCategories: Map<String, String> = emptyMap(),
    repository: CourseBackgroundRepository,
    onBackgroundTransitionTriggered: (CourseBackgroundTransitionEvent) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isDark = LocalAppState.current.isDarkTheme
    val scope = rememberCoroutineScope()

    var retainedCourse by remember { mutableStateOf(course) }
    if (course != null) {
        retainedCourse = course
    }
    val displayCourse = course ?: retainedCourse
    var saveFailureTick by remember(displayCourse?.id) { mutableIntStateOf(0) }

    MiuixHalfSheet(
        show = course != null,
        title = "课程方块背景",
        subtitle = displayCourse?.let {
            buildString {
                append(it.title)
                if (it.location.isNotBlank()) append(" · ${it.location}")
            }
        },
        onDismissRequest = onDismiss
    ) { _ ->
        if (displayCourse != null) {
            CourseBackgroundConfigContent(
                course = displayCourse,
                allCourses = allCourses,
                timeConfig = timeConfig,
                defaultResolvedHex = defaultResolvedHex,
                backgroundsMap = backgroundsMap,
                subjectCategories = subjectCategories,
                isDark = isDark,
                saveFailureTick = saveFailureTick,
                onCancel = onDismiss,
                onSaveSolid = { applyScope, hex, syncWidget ->
                    val transitionEvent = buildBackgroundTransitionEvent(
                        eventId = System.nanoTime(),
                        editedCourse = displayCourse,
                        applyScope = applyScope,
                        targetMode = CourseBackgroundMode.SOLID,
                        targetSolidHex = hex,
                        isNewCroppedImage = false,
                        reusedImageFileName = null,
                        allCourses = allCourses,
                        previousBackgrounds = backgroundsMap,
                        resolveDefaultFill = resolveDefaultFillForCourse,
                        subjectOverrides = subjectCategories
                    )
                    scope.launch {
                        repository.saveSolidBackground(displayCourse, applyScope, hex, syncToWidget = syncWidget)
                            .onSuccess {
                                if (transitionEvent != null) {
                                    onBackgroundTransitionTriggered(transitionEvent)
                                }
                                onDismiss()
                            }
                            .onFailure { err ->
                                saveFailureTick++
                                Toast.makeText(context, err.message ?: "保存失败", Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onSaveImage = { applyScope, newSourceBmp, croppedBmp, existingFile, existingSharedSource, existingLum, existingHighVar, cropParams, syncWidget, widgetCropParams, widgetLum, widgetHighVar ->
                    val transitionEvent = buildBackgroundTransitionEvent(
                        eventId = System.nanoTime(),
                        editedCourse = displayCourse,
                        applyScope = applyScope,
                        targetMode = CourseBackgroundMode.IMAGE,
                        targetSolidHex = null,
                        isNewCroppedImage = croppedBmp != null,
                        reusedImageFileName = existingFile,
                        allCourses = allCourses,
                        previousBackgrounds = backgroundsMap,
                        resolveDefaultFill = resolveDefaultFillForCourse,
                        subjectOverrides = subjectCategories
                    )
                    scope.launch {
                        repository.saveImageBackground(
                            course = displayCourse,
                            applyScope = applyScope,
                            newSourceBitmap = newSourceBmp,
                            croppedBitmap = croppedBmp,
                            existingImageFileName = existingFile,
                            existingIsSharedSource = existingSharedSource,
                            existingLuminance = existingLum,
                            existingHighVariance = existingHighVar,
                            cropParams = cropParams,
                            syncToWidget = syncWidget,
                            widgetCropParams = widgetCropParams,
                            widgetLuminance = widgetLum,
                            widgetHighVariance = widgetHighVar
                        )
                            .onSuccess {
                                if (transitionEvent != null) {
                                    onBackgroundTransitionTriggered(transitionEvent)
                                }
                                onDismiss()
                            }
                            .onFailure { err ->
                                saveFailureTick++
                                Toast.makeText(context, err.message ?: "保存图片背景失败", Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onSaveGif = { applyScope, gifDraft, existingGifFile, existingLum, existingHighVar, gifCropParams, isGifMainCropChanged, syncWidget, widgetCropParams, widgetLum, widgetHighVar ->
                    val transitionEvent = buildBackgroundTransitionEvent(
                        eventId = System.nanoTime(),
                        editedCourse = displayCourse,
                        applyScope = applyScope,
                        targetMode = CourseBackgroundMode.GIF,
                        targetSolidHex = null,
                        isNewCroppedImage = gifDraft != null || isGifMainCropChanged,
                        reusedImageFileName = existingGifFile,
                        allCourses = allCourses,
                        previousBackgrounds = backgroundsMap,
                        resolveDefaultFill = resolveDefaultFillForCourse,
                        subjectOverrides = subjectCategories
                    )
                    scope.launch {
                        repository.saveGifBackground(
                            course = displayCourse,
                            applyScope = applyScope,
                            gifDraft = gifDraft,
                            existingGifFileName = existingGifFile,
                            existingLuminance = existingLum,
                            existingHighVariance = existingHighVar,
                            cropParams = gifCropParams,
                            syncToWidget = syncWidget,
                            widgetCropParams = widgetCropParams,
                            widgetLuminance = widgetLum,
                            widgetHighVariance = widgetHighVar
                        )
                            .onSuccess {
                                if (transitionEvent != null) {
                                    onBackgroundTransitionTriggered(transitionEvent)
                                }
                                onDismiss()
                            }
                            .onFailure { err ->
                                saveFailureTick++
                                Toast.makeText(context, err.message ?: "保存 GIF 背景失败", Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onSaveDefault = { applyScope ->
                    val transitionEvent = buildBackgroundTransitionEvent(
                        eventId = System.nanoTime(),
                        editedCourse = displayCourse,
                        applyScope = applyScope,
                        targetMode = CourseBackgroundMode.DEFAULT,
                        targetSolidHex = null,
                        isNewCroppedImage = false,
                        reusedImageFileName = null,
                        allCourses = allCourses,
                        previousBackgrounds = backgroundsMap,
                        resolveDefaultFill = resolveDefaultFillForCourse,
                        subjectOverrides = subjectCategories
                    )
                    scope.launch {
                        repository.resetToDefault(displayCourse, applyScope)
                            .onSuccess {
                                if (transitionEvent != null) {
                                    onBackgroundTransitionTriggered(transitionEvent)
                                }
                                onDismiss()
                            }
                            .onFailure { err ->
                                saveFailureTick++
                                Toast.makeText(context, err.message ?: "恢复默认失败", Toast.LENGTH_SHORT).show()
                            }
                    }
                }
            )
        }
    }
}

private enum class CropEditTarget {
    MAIN_PAGE,
    DESKTOP_WIDGET
}

@Composable
private fun CourseBackgroundConfigContent(
    course: CourseItem,
    allCourses: List<CourseItem>,
    timeConfig: ScheduleTimeConfigState,
    defaultResolvedHex: String?,
    backgroundsMap: Map<String, CourseBlockBackground>,
    subjectCategories: Map<String, String>,
    isDark: Boolean,
    saveFailureTick: Int,
    onCancel: () -> Unit,
    onSaveSolid: (CourseBackgroundScope, String, Boolean) -> Unit,
    onSaveImage: (
        applyScope: CourseBackgroundScope,
        newSourceBitmap: Bitmap?,
        croppedBitmap: Bitmap?,
        existingImageFileName: String?,
        existingIsSharedSource: Boolean,
        existingLuminance: Float,
        existingHighVariance: Boolean,
        cropParams: CourseBackgroundCropParams,
        syncToWidget: Boolean,
        widgetCropParams: CourseBackgroundCropParams?,
        widgetLuminance: Float?,
        widgetHighVariance: Boolean?
    ) -> Unit,
    onSaveGif: (
        applyScope: CourseBackgroundScope,
        gifDraft: GifPreviewDraft?,
        existingGifFileName: String?,
        existingLuminance: Float,
        existingHighVariance: Boolean,
        gifCropParams: CourseBackgroundCropParams,
        isGifMainCropChanged: Boolean,
        syncToWidget: Boolean,
        widgetCropParams: CourseBackgroundCropParams?,
        widgetLuminance: Float?,
        widgetHighVariance: Boolean?
    ) -> Unit,
    onSaveDefault: (CourseBackgroundScope) -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val resolvedSubject = remember(course, subjectCategories) {
        CourseSubjectClassifier.resolveCategory(course, subjectCategories)
    }
    val resolvedExisting = remember(course.id, backgroundsMap, subjectCategories) {
        CourseBackgroundIdentity.resolve(course, backgroundsMap, subjectCategories)
    }
    val matchingGroupCount = remember(course, allCourses) {
        CourseBackgroundIdentity.countMatchingGroupBlocks(course, allCourses).coerceAtLeast(1)
    }
    val matchingSubjectCount = remember(course, allCourses, subjectCategories) {
        CourseBackgroundIdentity.countMatchingSubjectBlocks(course, allCourses, subjectCategories).coerceAtLeast(1)
    }
    val targetAspectRatio = remember(course, timeConfig) {
        estimateCourseBlockAspectRatio(course, timeConfig)
    }
    val widgetAspectRatio = remember(context) {
        ScheduleWidgetProvider.estimateActiveSlotAspectRatio(context)
    }
    val widgetSampleMetaLine = remember(course, timeConfig) {
        val startMin = course.resolvedTimeRange(timeConfig).first
        ScheduleWidgetProvider.formatCourseMetaLine(
            status = WidgetCourseVisualStatus.UPCOMING_LATER,
            formattedStartTime = if (course.isAllDay) "全天" else ScheduleTimeConfig.formatMinute(startMin),
            location = course.location
        )
    }
    val defaultPalette = remember(course, isDark, defaultResolvedHex) {
        CoursePalette.styleForCourse(course, isDark, defaultResolvedHex)
    }

    val initialConfig = resolvedExisting.effectiveConfig
    val initialMode = initialConfig?.mode ?: CourseBackgroundMode.SOLID
    val initialScope = when {
        resolvedExisting.instanceConfig != null -> CourseBackgroundScope.INSTANCE
        resolvedExisting.groupConfig != null -> CourseBackgroundScope.GROUP
        resolvedExisting.subjectConfig != null -> CourseBackgroundScope.SUBJECT
        else -> CourseBackgroundScope.INSTANCE
    }
    val initialSolidArgb = remember(initialConfig, defaultResolvedHex, defaultPalette) {
        CourseBackgroundMath.parseHexToArgb(initialConfig?.colorHex)
            ?: CourseBackgroundMath.parseHexToArgb(defaultResolvedHex)
            ?: 0xFF3A82F6.toInt()
    }
    val initialHsv = remember(initialSolidArgb) {
        CourseBackgroundMath.argbToHsv(initialSolidArgb)
    }

    var selectedMode by remember(course.id) { mutableStateOf(initialMode) }
    var selectedScope by remember(course.id) { mutableStateOf(initialScope) }
    var syncToWidget by remember(course.id) { mutableStateOf(initialConfig?.syncToWidget ?: false) }
    var widgetScrimMode by remember(context) { mutableStateOf(ScheduleWidgetSettings.getTextScrimMode(context)) }
    var widgetBlurWidth by remember(context) {
        mutableFloatStateOf(ScheduleWidgetSettings.getProgressiveBlurWidth(context))
    }
    var widgetBlurWidthEditTick by remember(course.id) { mutableIntStateOf(0) }
    LaunchedEffect(widgetBlurWidthEditTick) {
        if (widgetBlurWidthEditTick > 0) {
            delay(160L)
            ScheduleWidgetProvider.clearRenderFingerprints()
            ScheduleWidgetProvider.refreshAllWidgets(context)
        }
    }

    var hueDeg by remember(course.id) { mutableFloatStateOf(initialHsv.first) }
    var saturation by remember(course.id) { mutableFloatStateOf(initialHsv.second) }
    var brightness by remember(course.id) { mutableFloatStateOf(initialHsv.third.coerceAtLeast(0.18f)) }

    // Static image draft + shared original source (single file on disk, independent main/widget crops)
    val initialImageConfig = initialConfig?.takeIf { it.mode == CourseBackgroundMode.IMAGE }
    var existingImageFile by remember(course.id) {
        mutableStateOf(initialImageConfig?.imageFileName)
    }
    var existingIsSharedSource by remember(course.id) {
        mutableStateOf(initialImageConfig?.isSharedSource ?: false)
    }
    var existingImageBitmap by remember(course.id) {
        mutableStateOf<ImageBitmap?>(CourseBackgroundImageStore.getCachedForConfig(initialImageConfig))
    }
    var draftOriginalSourceBitmap by remember(course.id) { mutableStateOf<Bitmap?>(null) }
    var draftCroppedBitmap by remember(course.id) { mutableStateOf<Bitmap?>(null) }
    var draftCroppedImageBitmap by remember(course.id) { mutableStateOf<ImageBitmap?>(null) }
    var draftLuminance by remember(course.id) {
        mutableFloatStateOf(initialConfig?.imageLuminance ?: 0.35f)
    }
    var draftHighVariance by remember(course.id) {
        mutableStateOf(initialConfig?.imageHighVariance ?: false)
    }
    var draftCropParams by remember(course.id) {
        mutableStateOf(
            initialConfig?.cropParams?.copy(aspectRatio = targetAspectRatio)
                ?: CourseBackgroundCropParams(aspectRatio = targetAspectRatio)
        )
    }

    // Independent desktop widget crop state (never affects main-page crop)
    var draftWidgetCropParams by remember(course.id) {
        mutableStateOf(initialConfig?.widgetCropParams)
    }
    var draftWidgetPreviewBitmap by remember(course.id) { mutableStateOf<ImageBitmap?>(null) }
    var draftWidgetLuminance by remember(course.id) {
        mutableStateOf(initialConfig?.widgetImageLuminance)
    }
    var draftWidgetHighVariance by remember(course.id) {
        mutableStateOf(initialConfig?.widgetImageHighVariance)
    }

    // Animated GIF draft state (never flattened to static JPEG; supports independent main & widget crop)
    var existingGifFile by remember(course.id) {
        mutableStateOf(initialConfig?.takeIf { it.mode == CourseBackgroundMode.GIF }?.imageFileName)
    }
    var existingGifAsset by remember(course.id) {
        mutableStateOf<DecodedGifAsset?>(CourseBackgroundGifEngine.getCached(existingGifFile))
    }
    var draftGif by remember(course.id) { mutableStateOf<GifPreviewDraft?>(null) }
    var draftGifLuminance by remember(course.id) {
        mutableFloatStateOf(initialConfig?.takeIf { it.mode == CourseBackgroundMode.GIF }?.imageLuminance ?: 0.35f)
    }
    var draftGifHighVariance by remember(course.id) {
        mutableStateOf(initialConfig?.takeIf { it.mode == CourseBackgroundMode.GIF }?.imageHighVariance ?: false)
    }
    var draftGifCropParams by remember(course.id) {
        mutableStateOf(
            initialConfig?.takeIf { it.mode == CourseBackgroundMode.GIF }?.cropParams?.copy(aspectRatio = targetAspectRatio)
                ?: CourseBackgroundCropParams(aspectRatio = targetAspectRatio)
        )
    }
    var didEditGifMainCrop by remember(course.id) { mutableStateOf(false) }

    var activeCropTarget by remember(course.id) { mutableStateOf(CropEditTarget.MAIN_PAGE) }
    var isCroppingGif by remember(course.id) { mutableStateOf(false) }
    var croppingSourceBitmap by remember(course.id) { mutableStateOf<Bitmap?>(null) }
    var cropScale by remember(course.id) { mutableFloatStateOf(1f) }
    var cropOffsetX by remember(course.id) { mutableFloatStateOf(0f) }
    var cropOffsetY by remember(course.id) { mutableFloatStateOf(0f) }
    var cropRotationDeg by remember(course.id) { mutableFloatStateOf(0f) }
    var cropFillMode by remember(course.id) { mutableStateOf(CourseBackgroundFillMode.REPEAT) }
    var cropProgressiveBlur by remember(course.id) { mutableStateOf(true) }
    var isDecodingImage by remember(course.id) { mutableStateOf(false) }
    var isSaving by remember(course.id) { mutableStateOf(false) }
    var activeDecodeJob by remember(course.id) { mutableStateOf<Job?>(null) }

    LaunchedEffect(saveFailureTick) {
        if (saveFailureTick > 0) {
            isSaving = false
        }
    }

    LaunchedEffect(existingImageFile, existingIsSharedSource) {
        if (initialImageConfig != null && existingImageBitmap == null && !existingImageFile.isNullOrBlank()) {
            existingImageBitmap = CourseBackgroundImageStore.loadImageBitmapForConfig(context, initialImageConfig)
        }
    }

    LaunchedEffect(existingGifFile) {
        val gname = existingGifFile
        if (!gname.isNullOrBlank() && existingGifAsset == null) {
            existingGifAsset = CourseBackgroundGifEngine.loadGifAsset(context, gname)
        }
    }

    // Lazily populate live desktop widget preview bitmap when widget sync is enabled
    LaunchedEffect(
        syncToWidget,
        selectedMode,
        draftOriginalSourceBitmap,
        existingImageFile,
        draftGif,
        existingGifFile,
        draftWidgetCropParams,
        widgetAspectRatio
    ) {
        if (!syncToWidget) return@LaunchedEffect
        val params = (draftWidgetCropParams ?: CourseBackgroundCropParams(aspectRatio = widgetAspectRatio))
            .copy(aspectRatio = widgetAspectRatio)
        when (selectedMode) {
            CourseBackgroundMode.IMAGE -> {
                val loadedFromDisk = draftOriginalSourceBitmap == null
                val src = draftOriginalSourceBitmap?.takeIf { !it.isRecycled }
                    ?: existingImageFile?.takeIf { it.isNotBlank() }?.let {
                        CourseBackgroundImageStore.loadRawBitmapForRecrop(context, it)
                    }
                if (src != null && !src.isRecycled) {
                    try {
                        val (bmp, sampled) = CourseBackgroundImageStore.createWidgetCroppedPreview(src, params)
                        draftWidgetPreviewBitmap = bmp.asImageBitmap()
                        if (draftWidgetLuminance == null) {
                            draftWidgetLuminance = sampled.meanLuminance
                            draftWidgetHighVariance = sampled.isHighVariance
                        }
                    } catch (_: Throwable) {
                        // Ignore preview errors gracefully without crashing sheet
                    } finally {
                        if (loadedFromDisk && src !== draftOriginalSourceBitmap && !src.isRecycled) {
                            src.recycle()
                        }
                    }
                }
            }
            CourseBackgroundMode.GIF -> {
                val frame0 = withContext(Dispatchers.IO) {
                    val localDraft = draftGif
                    if (localDraft != null) {
                        CourseBackgroundGifEngine.decodeStaticFirstFrameFromBytes(localDraft.rawBytes)
                    } else {
                        CourseBackgroundGifEngine.decodeStaticFirstFrameForWidget(context, existingGifFile)
                    }
                }
                if (frame0 != null && !frame0.isRecycled) {
                    try {
                        val (bmp, sampled) = CourseBackgroundImageStore.createWidgetCroppedPreview(frame0, params)
                        draftWidgetPreviewBitmap = bmp.asImageBitmap()
                        if (draftWidgetLuminance == null) {
                            draftWidgetLuminance = sampled.meanLuminance
                            draftWidgetHighVariance = sampled.isHighVariance
                        }
                    } catch (_: Throwable) {
                        // Ignore preview errors gracefully without crashing sheet
                    } finally {
                        if (!frame0.isRecycled) {
                            frame0.recycle()
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    DisposableEffect(course.id) {
        onDispose {
            activeDecodeJob?.cancel()
            // Clear all Compose/draft Bitmap references immediately so GC + NativeAllocationRegistry
            // reclaim native pixel memory safely AFTER RenderThread & sheet exit animations finish
            // (never synchronously calling Bitmap.recycle() on UI-drawn Bitmaps).
            croppingSourceBitmap = null
            draftOriginalSourceBitmap = null
            draftCroppedBitmap = null
            draftCroppedImageBitmap = null
            draftWidgetPreviewBitmap = null
            draftGif = null
        }
    }

    fun openCropperForMain() {
        val localSrc = draftOriginalSourceBitmap?.takeIf { !it.isRecycled }
        val savedFile = existingImageFile
        val seedParams = if (localSrc != null || existingIsSharedSource) {
            draftCropParams
        } else {
            CourseBackgroundCropParams(aspectRatio = targetAspectRatio)
        }
        if (localSrc != null) {
            isCroppingGif = false
            activeCropTarget = CropEditTarget.MAIN_PAGE
            croppingSourceBitmap = localSrc
            cropScale = seedParams.scale
            cropOffsetX = seedParams.offsetX
            cropOffsetY = seedParams.offsetY
            cropRotationDeg = seedParams.rotationDeg
            cropFillMode = seedParams.fillMode
            cropProgressiveBlur = seedParams.progressiveBlur
            return
        }
        val fallbackBmp = draftCroppedBitmap?.takeIf { !it.isRecycled }
        if (fallbackBmp != null) {
            isCroppingGif = false
            activeCropTarget = CropEditTarget.MAIN_PAGE
            croppingSourceBitmap = fallbackBmp
            cropScale = 1f
            cropOffsetX = 0f
            cropOffsetY = 0f
            cropRotationDeg = 0f
            cropFillMode = draftCropParams.fillMode
            cropProgressiveBlur = draftCropParams.progressiveBlur
            return
        }
        if (!savedFile.isNullOrBlank()) {
            activeDecodeJob?.cancel()
            activeDecodeJob = coroutineScope.launch {
                isDecodingImage = true
                val loaded = CourseBackgroundImageStore.loadRawBitmapForRecrop(context, savedFile)
                isDecodingImage = false
                if (loaded != null) {
                    isCroppingGif = false
                    activeCropTarget = CropEditTarget.MAIN_PAGE
                    croppingSourceBitmap = loaded
                    cropScale = seedParams.scale
                    cropOffsetX = seedParams.offsetX
                    cropOffsetY = seedParams.offsetY
                    cropRotationDeg = seedParams.rotationDeg
                    cropFillMode = seedParams.fillMode
                    cropProgressiveBlur = seedParams.progressiveBlur
                } else {
                    Toast.makeText(context, "本地原图不存在，请重新选图", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun openCropperForMainGif() {
        val seed = draftGifCropParams
        activeDecodeJob?.cancel()
        activeDecodeJob = coroutineScope.launch {
            isDecodingImage = true
            val frame0 = withContext(Dispatchers.IO) {
                val localDraft = draftGif
                if (localDraft != null) {
                    CourseBackgroundGifEngine.decodeStaticFirstFrameFromBytes(localDraft.rawBytes)
                } else {
                    CourseBackgroundGifEngine.decodeStaticFirstFrameForWidget(context, existingGifFile)
                }
            }
            isDecodingImage = false
            if (frame0 != null) {
                isCroppingGif = true
                activeCropTarget = CropEditTarget.MAIN_PAGE
                croppingSourceBitmap = frame0
                cropScale = seed.scale
                cropOffsetX = seed.offsetX
                cropOffsetY = seed.offsetY
                cropRotationDeg = seed.rotationDeg
                cropFillMode = seed.fillMode
                cropProgressiveBlur = seed.progressiveBlur
            } else {
                Toast.makeText(context, "无法读取 GIF 首帧进行裁切", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openCropperForWidget() {
        val seed = draftWidgetCropParams ?: CourseBackgroundCropParams(aspectRatio = widgetAspectRatio)
        when (selectedMode) {
            CourseBackgroundMode.IMAGE -> {
                val localSrc = draftOriginalSourceBitmap?.takeIf { !it.isRecycled }
                if (localSrc != null) {
                    isCroppingGif = false
                    activeCropTarget = CropEditTarget.DESKTOP_WIDGET
                    croppingSourceBitmap = localSrc
                    cropScale = seed.scale
                    cropOffsetX = seed.offsetX
                    cropOffsetY = seed.offsetY
                    cropRotationDeg = seed.rotationDeg
                    cropFillMode = seed.fillMode
                    cropProgressiveBlur = seed.progressiveBlur
                    return
                }
                val savedFile = existingImageFile
                if (!savedFile.isNullOrBlank()) {
                    activeDecodeJob?.cancel()
                    activeDecodeJob = coroutineScope.launch {
                        isDecodingImage = true
                        val loaded = CourseBackgroundImageStore.loadRawBitmapForRecrop(context, savedFile)
                        isDecodingImage = false
                        if (loaded != null) {
                            isCroppingGif = false
                            activeCropTarget = CropEditTarget.DESKTOP_WIDGET
                            croppingSourceBitmap = loaded
                            cropScale = seed.scale
                            cropOffsetX = seed.offsetX
                            cropOffsetY = seed.offsetY
                            cropRotationDeg = seed.rotationDeg
                            cropFillMode = seed.fillMode
                            cropProgressiveBlur = seed.progressiveBlur
                        } else {
                            Toast.makeText(context, "本地原图不存在，请重新选图", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            CourseBackgroundMode.GIF -> {
                activeDecodeJob?.cancel()
                activeDecodeJob = coroutineScope.launch {
                    isDecodingImage = true
                    val frame0 = withContext(Dispatchers.IO) {
                        val localDraft = draftGif
                        if (localDraft != null) {
                            CourseBackgroundGifEngine.decodeStaticFirstFrameFromBytes(localDraft.rawBytes)
                        } else {
                            CourseBackgroundGifEngine.decodeStaticFirstFrameForWidget(context, existingGifFile)
                        }
                    }
                    isDecodingImage = false
                    if (frame0 != null) {
                        isCroppingGif = true
                        activeCropTarget = CropEditTarget.DESKTOP_WIDGET
                        croppingSourceBitmap = frame0
                        cropScale = seed.scale
                        cropOffsetX = seed.offsetX
                        cropOffsetY = seed.offsetY
                        cropRotationDeg = seed.rotationDeg
                        cropFillMode = seed.fillMode
                        cropProgressiveBlur = seed.progressiveBlur
                    } else {
                        Toast.makeText(context, "无法读取 GIF 首帧进行裁切", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            else -> Unit
        }
    }

    fun handlePickedGifUri(uri: Uri?) {
        if (uri == null) return
        activeDecodeJob?.cancel()
        activeDecodeJob = coroutineScope.launch {
            isDecodingImage = true
            val res = CourseBackgroundGifEngine.decodeGifDraftFromUri(context, uri)
            isDecodingImage = false
            res.onSuccess { parsed ->
                draftGif = parsed
                draftGifLuminance = parsed.luminance.meanLuminance
                draftGifHighVariance = parsed.luminance.isHighVariance
                draftGifCropParams = CourseBackgroundCropParams(aspectRatio = targetAspectRatio)
                didEditGifMainCrop = false
                // Reset independent widget crop when choosing a brand-new GIF
                draftWidgetCropParams = null
                draftWidgetPreviewBitmap = null
                draftWidgetLuminance = null
                draftWidgetHighVariance = null
                selectedMode = CourseBackgroundMode.GIF
                croppingSourceBitmap = null
                parsed.decoded.optimizationNotice?.let { hint ->
                    Toast.makeText(context, hint, Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                Toast.makeText(context, err.message ?: "无法载入 GIF 动图", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handlePickedStaticUri(uri: Uri?) {
        if (uri == null) return
        activeDecodeJob?.cancel()
        activeDecodeJob = coroutineScope.launch {
            isDecodingImage = true
            // If user selected a GIF from the general image picker, preserve animation by routing to GIF mode!
            if (CourseBackgroundGifEngine.isGifUri(context, uri)) {
                isDecodingImage = false
                handlePickedGifUri(uri)
                return@launch
            }
            val decoded = CourseBackgroundImageStore.decodeGalleryBitmap(context, uri)
            isDecodingImage = false
            if (decoded == null) {
                Toast.makeText(context, "无法读取所选图片，请更换其他图片", Toast.LENGTH_SHORT).show()
                return@launch
            }
            selectedMode = CourseBackgroundMode.IMAGE
            draftOriginalSourceBitmap = decoded
            // Reset independent widget crop cleanly when selecting a new source image
            draftWidgetCropParams = null
            draftWidgetPreviewBitmap = null
            draftWidgetLuminance = null
            draftWidgetHighVariance = null
            isCroppingGif = false
            activeCropTarget = CropEditTarget.MAIN_PAGE
            croppingSourceBitmap = decoded
            cropScale = 1f
            cropOffsetX = 0f
            cropOffsetY = 0f
            cropRotationDeg = 0f
            cropFillMode = CourseBackgroundFillMode.REPEAT
            cropProgressiveBlur = true
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> handlePickedStaticUri(uri) }

    val fallbackContentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> handlePickedStaticUri(uri) }

    val gifVisualPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> handlePickedGifUri(uri) }

    val gifContentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri -> handlePickedGifUri(uri) }

    fun launchGalleryPicker() {
        runCatching {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }.onFailure {
            runCatching {
                fallbackContentLauncher.launch("image/*")
            }.onFailure {
                Toast.makeText(context, "无法打开系统相册", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun launchGifPicker() {
        runCatching {
            gifVisualPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.SingleMimeType("image/gif"))
            )
        }.onFailure {
            runCatching {
                gifContentLauncher.launch("image/gif")
            }.onFailure {
                Toast.makeText(context, "无法打开系统相册选择 GIF", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val currentSolidArgb = CourseBackgroundMath.hsvToArgb(hueDeg, saturation, brightness)
    val currentSolidHex = CourseBackgroundMath.argbToHex(currentSolidArgb)
    val previewImageBitmap: ImageBitmap? = draftCroppedImageBitmap ?: existingImageBitmap
    val previewGifAsset: DecodedGifAsset? = draftGif?.decoded ?: existingGifAsset
    val hasConfirmedImage = selectedMode == CourseBackgroundMode.IMAGE &&
        (draftCroppedBitmap != null || (!existingImageFile.isNullOrBlank() && existingImageBitmap != null))
    val hasConfirmedGif = selectedMode == CourseBackgroundMode.GIF &&
        (draftGif != null || (!existingGifFile.isNullOrBlank() && existingGifAsset != null))

    val isCropStageActive = croppingSourceBitmap != null

    BackHandler(enabled = isCropStageActive) {
        croppingSourceBitmap = null
    }

    // Nonlinear directional transition between Main Config and Inline Cropper
    AnimatedContent(
        targetState = isCropStageActive,
        transitionSpec = {
            val forwardToCrop = targetState && !initialState
            val enter = slideInHorizontally(
                animationSpec = tween(
                    durationMillis = 340,
                    easing = PageMotionController.NaturalTrackEasing
                ),
                initialOffsetX = { fullWidth ->
                    if (forwardToCrop) (fullWidth * 0.26f).roundToInt() else -(fullWidth * 0.18f).roundToInt()
                }
            ) + scaleIn(
                initialScale = if (forwardToCrop) 0.965f else 0.975f,
                animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f)
            ) + fadeIn(
                animationSpec = tween(
                    durationMillis = 250,
                    easing = MiuixHalfSheetDefaults.EnterEasing
                )
            )

            val exit = slideOutHorizontally(
                animationSpec = tween(
                    durationMillis = 270,
                    easing = MiuixHalfSheetDefaults.ExitEasing
                ),
                targetOffsetX = { fullWidth ->
                    if (forwardToCrop) -(fullWidth * 0.14f).roundToInt() else (fullWidth * 0.26f).roundToInt()
                }
            ) + scaleOut(
                targetScale = 0.965f,
                animationSpec = tween(
                    durationMillis = 240,
                    easing = MiuixHalfSheetDefaults.ExitEasing
                )
            ) + fadeOut(
                animationSpec = tween(
                    durationMillis = 190,
                    easing = MiuixHalfSheetDefaults.ExitEasing
                )
            )

            (enter togetherWith exit) using SizeTransform(
                clip = false,
                sizeAnimationSpec = { _, _ ->
                    spring(dampingRatio = 0.86f, stiffness = 380f)
                }
            )
        },
        label = "CourseBgSheetStageNonlinear"
    ) { inCropStage ->
        val srcBmp = croppingSourceBitmap?.takeIf { !it.isRecycled }
        if (inCropStage && srcBmp != null) {
            val isWidgetCrop = activeCropTarget == CropEditTarget.DESKTOP_WIDGET
            val activeAspectRatio = if (isWidgetCrop) widgetAspectRatio else targetAspectRatio
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (isWidgetCrop) "桌面组件独立裁切" else "主界面裁剪与自由旋转",
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isWidgetCrop) {
                            "按桌面组件宽高比独立自由裁切（支持顺序拼接或镜像排布，并可开关边缘渐进模糊）"
                        } else {
                            "支持自由缩小、平移与旋转超出原图范围，可选择顺序拼接或镜像排布并开关边缘渐进模糊"
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }

                InlineCourseImageCropper(
                    sourceBitmap = srcBmp,
                    courseTitle = course.title,
                    courseMetaPreview = widgetSampleMetaLine,
                    targetAspectRatio = activeAspectRatio,
                    isWidgetTarget = isWidgetCrop,
                    scale = cropScale,
                    offsetX = cropOffsetX,
                    offsetY = cropOffsetY,
                    rotationDeg = cropRotationDeg,
                    fillMode = cropFillMode,
                    progressiveBlur = cropProgressiveBlur,
                    onTransformChange = { newScale, newOx, newOy, newRot ->
                        cropScale = newScale
                        cropOffsetX = newOx
                        cropOffsetY = newOy
                        cropRotationDeg = newRot
                    }
                )

                // Out-of-bounds tiling arrangement + independent progressive blur switch (per target)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "超范围填充排布",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (isWidgetCrop) "仅影响桌面组件" else "仅影响主页面",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                )
                            }
                            val fillModes = listOf(
                                CourseBackgroundFillMode.REPEAT,
                                CourseBackgroundFillMode.MIRROR
                            )
                            TabRowWithContour(
                                tabs = fillModes.map { it.label },
                                selectedTabIndex = fillModes.indexOf(cropFillMode).coerceAtLeast(0),
                                onTabSelected = { idx ->
                                    cropFillMode = fillModes.getOrElse(idx) { CourseBackgroundFillMode.REPEAT }
                                }
                            )
                            Text(
                                text = when (cropFillMode) {
                                    CourseBackgroundFillMode.REPEAT ->
                                        "按原图正常顺序横向与纵向重复拼接（1234-1234-1234）"
                                    CourseBackgroundFillMode.MIRROR ->
                                        "按相邻镜像交替翻转排布（4321-1234-4321），边缘连续衔接"
                                },
                                fontSize = 11.sp,
                                lineHeight = 14.5.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        SwitchPreference(
                            title = "边缘渐进模糊",
                            summary = if (cropProgressiveBlur) {
                                "已开启：原图主体清晰，超出区域由边缘向外渐进增强高斯模糊"
                            } else {
                                "已关闭：超出区域直接清晰展示当前排布方式"
                            },
                            checked = cropProgressiveBlur,
                            onCheckedChange = { cropProgressiveBlur = it }
                        )
                    }
                }

                // Continuous Free-Rotation Dial (-180° .. +180°) with quick ±90° & Reset (NO zoom slider)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    ),
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "自由旋转",
                                    style = MiuixTheme.textStyles.footnote1,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.onSurface
                                )
                                val angleStr = String.format(Locale.US, "%+.1f°", cropRotationDeg)
                                    .replace("+0.0°", "0.0°")
                                    .replace("-0.0°", "0.0°")
                                Text(
                                    text = angleStr,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.primary
                                )
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        cropRotationDeg = CourseBackgroundCropParams.normalizeAngleDeg(cropRotationDeg - 90f)
                                    },
                                    minWidth = 30.dp,
                                    minHeight = 30.dp
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.RotateLeft,
                                        contentDescription = "逆时针90度",
                                        tint = MiuixTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        cropRotationDeg = CourseBackgroundCropParams.normalizeAngleDeg(cropRotationDeg + 90f)
                                    },
                                    minWidth = 30.dp,
                                    minHeight = 30.dp
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.RotateRight,
                                        contentDescription = "顺时针90度",
                                        tint = MiuixTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                                SmallStepPill("重置") {
                                    cropRotationDeg = 0f
                                    cropScale = 1f
                                    cropOffsetX = 0f
                                    cropOffsetY = 0f
                                }
                            }
                        }

                        FreeRotationDial(
                            angleDeg = cropRotationDeg,
                            onAngleChange = { nextAngle ->
                                cropRotationDeg = nextAngle
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isWidgetCrop && !isCroppingGif) {
                        TextButton(
                            text = "重选图片",
                            onClick = { launchGalleryPicker() },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    TextButton(
                        text = "返回",
                        onClick = { croppingSourceBitmap = null },
                        modifier = Modifier.weight(0.85f)
                    )
                    TextButton(
                        text = if (isWidgetCrop) "确认组件裁切" else "确认裁剪",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = !isDecodingImage,
                        onClick = {
                            val params = CourseBackgroundCropParams(
                                scale = cropScale,
                                offsetX = cropOffsetX,
                                offsetY = cropOffsetY,
                                aspectRatio = activeAspectRatio,
                                rotationDeg = cropRotationDeg,
                                fillMode = cropFillMode,
                                progressiveBlur = cropProgressiveBlur
                            ).normalized()
                            activeDecodeJob?.cancel()
                            activeDecodeJob = coroutineScope.launch {
                                isDecodingImage = true
                                try {
                                    if (srcBmp.isRecycled) {
                                        Toast.makeText(context, "图片已失效，请重新选择", Toast.LENGTH_SHORT).show()
                                        croppingSourceBitmap = null
                                        return@launch
                                    }
                                    val activeKey = if (isCroppingGif) existingGifFile else existingImageFile
                                    if (isWidgetCrop) {
                                        val (croppedWidget, sampledWidget) =
                                            CourseBackgroundImageStore.createWidgetCroppedPreview(
                                                source = srcBmp,
                                                cropParams = params,
                                                backdropCacheKey = activeKey
                                            )
                                        draftWidgetCropParams = params
                                        draftWidgetPreviewBitmap = croppedWidget.asImageBitmap()
                                        draftWidgetLuminance = sampledWidget.meanLuminance
                                        draftWidgetHighVariance = sampledWidget.isHighVariance
                                    } else if (isCroppingGif) {
                                        val (croppedSample, sampledGif) =
                                            CourseBackgroundImageStore.createCroppedPreview(
                                                source = srcBmp,
                                                cropParams = params,
                                                backdropCacheKey = activeKey
                                            )
                                        // Pure offscreen sample bitmap (never passed to Compose UI) -> safe to recycle immediately
                                        if (!croppedSample.isRecycled) {
                                            croppedSample.recycle()
                                        }
                                        draftGifCropParams = params
                                        draftGifLuminance = sampledGif.meanLuminance
                                        draftGifHighVariance = sampledGif.isHighVariance
                                        didEditGifMainCrop = true
                                        selectedMode = CourseBackgroundMode.GIF
                                    } else {
                                        val (cropped, sampled) = CourseBackgroundImageStore.createCroppedPreview(
                                            source = srcBmp,
                                            cropParams = params,
                                            backdropCacheKey = activeKey
                                        )
                                        draftCroppedBitmap = cropped
                                        draftCroppedImageBitmap = cropped.asImageBitmap()
                                        draftLuminance = sampled.meanLuminance
                                        draftHighVariance = sampled.isHighVariance
                                        draftCropParams = params
                                        selectedMode = CourseBackgroundMode.IMAGE
                                    }
                                    // Drop cropper state reference without synchronously recycling srcBmp so
                                    // AnimatedContent's 270ms exit transition never draws a recycled Bitmap.
                                    croppingSourceBitmap = null
                                } catch (e: Throwable) {
                                    Toast.makeText(context, e.message ?: "裁剪失败，请重试", Toast.LENGTH_SHORT).show()
                                } finally {
                                    isDecodingImage = false
                                }
                            }
                        },
                        modifier = Modifier.weight(1.15f)
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Live Course Block Preview Stage
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    ),
                    insideMargin = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val previewHeightDp = 116.dp
                        val previewWidthDp = (previewHeightDp.value * targetAspectRatio).coerceIn(64f, 124f).dp

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surface)
                                .border(0.75.dp, MiuixTheme.colorScheme.dividerLine, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CourseBlockBackgroundPreview(
                                course = course,
                                mode = selectedMode,
                                defaultPalette = defaultPalette,
                                solidArgb = currentSolidArgb,
                                imageBitmap = previewImageBitmap,
                                gifAsset = previewGifAsset,
                                gifCropParams = draftGifCropParams,
                                imageLuminance = if (selectedMode == CourseBackgroundMode.GIF) draftGifLuminance else draftLuminance,
                                imageHighVariance = if (selectedMode == CourseBackgroundMode.GIF) draftGifHighVariance else draftHighVariance,
                                modifier = Modifier
                                    .width(previewWidthDp)
                                    .height(previewHeightDp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "实时方块预览",
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            val activeAdaptive = when (selectedMode) {
                                CourseBackgroundMode.DEFAULT -> null
                                CourseBackgroundMode.SOLID -> CourseBackgroundMath.adaptiveTextStyleForSolid(currentSolidArgb)
                                CourseBackgroundMode.IMAGE -> CourseBackgroundMath.adaptiveTextStyleForImage(
                                    draftLuminance,
                                    draftHighVariance
                                )
                                CourseBackgroundMode.GIF -> CourseBackgroundMath.adaptiveTextStyleForImage(
                                    draftGifLuminance,
                                    draftGifHighVariance
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MiuixTagBadge(
                                    text = when (selectedMode) {
                                        CourseBackgroundMode.DEFAULT -> "默认配色"
                                        CourseBackgroundMode.SOLID -> currentSolidHex
                                        CourseBackgroundMode.IMAGE -> if (hasConfirmedImage) "已选图片" else "待选图片"
                                        CourseBackgroundMode.GIF -> if (hasConfirmedGif) "GIF 动图" else "待选动图"
                                    },
                                    accent = MiuixTheme.colorScheme.primary
                                )
                                if (activeAdaptive != null) {
                                    MiuixTagBadge(
                                        text = if (activeAdaptive.useLightText) "浅色高对比" else "深色高对比",
                                        accent = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    )
                                }
                                MiuixTagBadge(
                                    text = "科目 · $resolvedSubject",
                                    accent = MiuixTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = when (selectedMode) {
                                    CourseBackgroundMode.DEFAULT -> "保存后将恢复课程原有配色规则"
                                    CourseBackgroundMode.SOLID -> "已按背景明暗自动匹配高对比文字色"
                                    CourseBackgroundMode.IMAGE -> "已自适应高对比文字色与轻量渐变可读遮罩"
                                    CourseBackgroundMode.GIF -> "支持循环播放与共享帧缓存，不可见时自动暂停"
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                            if ((resolvedExisting.groupConfig != null || resolvedExisting.subjectConfig != null) &&
                                selectedScope == CourseBackgroundScope.INSTANCE
                            ) {
                                Text(
                                    text = "当前同类/同科目已有背景，此配置将仅优先覆盖本方块",
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // 2. Background Type Tabs (`纯色` | `图片` | `动图`)
                val customModes = listOf(
                    CourseBackgroundMode.SOLID,
                    CourseBackgroundMode.IMAGE,
                    CourseBackgroundMode.GIF
                )
                val selectedTabIdx = when (selectedMode) {
                    CourseBackgroundMode.IMAGE -> 1
                    CourseBackgroundMode.GIF -> 2
                    else -> 0
                }
                TabRowWithContour(
                    tabs = customModes.map { it.label },
                    selectedTabIndex = selectedTabIdx,
                    onTabSelected = { idx ->
                        selectedMode = customModes.getOrElse(idx) { CourseBackgroundMode.SOLID }
                    }
                )

                // 3. Nonlinear directional mode panel transition
                AnimatedContent(
                    targetState = selectedMode,
                    transitionSpec = {
                        fun modeOrder(m: CourseBackgroundMode): Int = when (m) {
                            CourseBackgroundMode.DEFAULT -> -1
                            CourseBackgroundMode.SOLID -> 0
                            CourseBackgroundMode.IMAGE -> 1
                            CourseBackgroundMode.GIF -> 2
                        }
                        val dir = if (modeOrder(targetState) >= modeOrder(initialState)) 1 else -1
                        val enter = slideInHorizontally(
                            animationSpec = tween(
                                durationMillis = 300,
                                easing = PageMotionController.NaturalTrackEasing
                            ),
                            initialOffsetX = { (it * 0.18f * dir).roundToInt() }
                        ) + fadeIn(
                            animationSpec = tween(220, easing = MiuixHalfSheetDefaults.EnterEasing)
                        )
                        val exit = slideOutHorizontally(
                            animationSpec = tween(
                                durationMillis = 220,
                                easing = MiuixHalfSheetDefaults.ExitEasing
                            ),
                            targetOffsetX = { (-it * 0.14f * dir).roundToInt() }
                        ) + fadeOut(
                            animationSpec = tween(160, easing = MiuixHalfSheetDefaults.ExitEasing)
                        )
                        (enter togetherWith exit) using SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ ->
                                spring(dampingRatio = 0.86f, stiffness = 400f)
                            }
                        )
                    },
                    label = "CourseBgModePanelNonlinear"
                ) { activeMode ->
                    when (activeMode) {
                        CourseBackgroundMode.DEFAULT -> {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.defaultColors(
                                    color = MiuixTheme.colorScheme.secondaryContainer
                                ),
                                insideMargin = PaddingValues(14.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "即将恢复默认背景",
                                            style = MiuixTheme.textStyles.body2,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = when (selectedScope) {
                                                CourseBackgroundScope.INSTANCE ->
                                                    "点击「保存」后仅当前方块恢复默认配色，也可切换上方标签继续自定义"
                                                CourseBackgroundScope.GROUP ->
                                                    "点击「保存」后整个同类课程恢复默认配色，也可切换上方标签继续自定义"
                                                CourseBackgroundScope.SUBJECT ->
                                                    "点击「保存」后将清除科目「$resolvedSubject」的共享背景，也可切换上方标签继续自定义"
                                            },
                                            style = MiuixTheme.textStyles.footnote1,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                        )
                                    }
                                }
                            }
                        }

                        CourseBackgroundMode.SOLID -> {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.defaultColors(
                                    color = MiuixTheme.colorScheme.secondaryContainer
                                ),
                                insideMargin = PaddingValues(14.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Palette,
                                                contentDescription = null,
                                                tint = MiuixTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = "自由色轮选色",
                                                style = MiuixTheme.textStyles.body2,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MiuixTheme.colorScheme.onSurface
                                            )
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(16.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(currentSolidArgb))
                                                    .border(1.dp, MiuixTheme.colorScheme.dividerLine, CircleShape)
                                            )
                                            Text(
                                                text = currentSolidHex,
                                                fontSize = 11.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    ColorWheelPicker(
                                        hueDeg = hueDeg,
                                        saturation = saturation,
                                        brightness = brightness,
                                        onHueSatChange = { h, s ->
                                            hueDeg = h
                                            saturation = s
                                        },
                                        modifier = Modifier.size(176.dp)
                                    )

                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "亮度",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                            Text(
                                                text = "${(brightness * 100f).roundToInt()}%",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurface
                                            )
                                        }
                                        val fullBrightColor = Color(CourseBackgroundMath.hsvToArgb(hueDeg, saturation, 1f))
                                        MiuixGradientSliderBar(
                                            fraction = brightness,
                                            startColor = Color(0xFF14161B),
                                            endColor = fullBrightColor,
                                            onFractionChange = { b ->
                                                brightness = b.coerceIn(0.08f, 1f)
                                            }
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CoursePalette.swatchHexes.take(8).forEach { hex ->
                                            val argb = CourseBackgroundMath.parseHexToArgb(hex) ?: return@forEach
                                            val isSame = currentSolidHex.equals(hex, ignoreCase = true)
                                            Box(
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(argb))
                                                    .border(
                                                        width = if (isSame) 2.5.dp else 1.dp,
                                                        color = if (isSame) MiuixTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.45f),
                                                        shape = CircleShape
                                                    )
                                                    .clickable {
                                                        val (h, s, v) = CourseBackgroundMath.argbToHsv(argb)
                                                        hueDeg = h
                                                        saturation = s
                                                        brightness = v
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isSame) {
                                                    val ink = CourseBackgroundMath.adaptiveTextStyleForSolid(argb).titleColor
                                                    Icon(
                                                        imageVector = Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = ink,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        CourseBackgroundMode.IMAGE -> {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.defaultColors(
                                    color = MiuixTheme.colorScheme.secondaryContainer
                                ),
                                insideMargin = PaddingValues(14.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Image,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = if (hasConfirmedImage) "背景图片已就绪" else "从相册选择并裁剪图片",
                                                style = MiuixTheme.textStyles.body2,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MiuixTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = "选图后可自由旋转并裁剪构图，保存后以轻量高斯模糊平滑过渡",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    if (isDecodingImage) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            InfiniteProgressIndicator(size = 20.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "正在载入图片…",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = { launchGalleryPicker() },
                                            minHeight = 40.dp,
                                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PhotoLibrary,
                                                contentDescription = null,
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = if (hasConfirmedImage) "更换图片" else "选择相册图片",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MiuixTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }

                                        if (hasConfirmedImage) {
                                            Button(
                                                onClick = { openCropperForMain() },
                                                minHeight = 40.dp,
                                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                                modifier = Modifier.weight(0.85f)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Crop,
                                                    contentDescription = null,
                                                    tint = MiuixTheme.colorScheme.onSurface,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    text = "裁剪旋转",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MiuixTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        CourseBackgroundMode.GIF -> {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.defaultColors(
                                    color = MiuixTheme.colorScheme.secondaryContainer
                                ),
                                insideMargin = PaddingValues(14.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.GifBox,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = if (hasConfirmedGif) "GIF 动图已就绪" else "从相册选择 GIF 动图",
                                                style = MiuixTheme.textStyles.body2,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MiuixTheme.colorScheme.onSurface
                                            )
                                            val metaHint = previewGifAsset?.let { asset ->
                                                buildString {
                                                    append("${asset.widthPx}×${asset.heightPx} · ${asset.frames.size} 帧循环")
                                                    asset.optimizationNotice?.let { append(" · $it") }
                                                }
                                            } ?: "保留原动画帧率与透明区域，自动按方块尺寸缩放并共享缓存"
                                            Text(
                                                text = metaHint,
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    if (isDecodingImage) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            InfiniteProgressIndicator(size = 20.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "正在解析 GIF 动图…",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = { launchGifPicker() },
                                            minHeight = 40.dp,
                                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.GifBox,
                                                contentDescription = null,
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = if (hasConfirmedGif) "更换动图" else "选择 GIF 动图",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MiuixTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        if (hasConfirmedGif) {
                                            Button(
                                                onClick = { openCropperForMainGif() },
                                                minHeight = 40.dp,
                                                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                                modifier = Modifier.weight(0.85f)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Crop,
                                                    contentDescription = null,
                                                    tint = MiuixTheme.colorScheme.onSurface,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    text = "裁剪旋转",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MiuixTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. Scope Selector (仅当前方块 / 整个同类课程 / 应用到该科目的所有课程)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.defaultColors(
                        color = MiuixTheme.colorScheme.secondaryContainer
                    ),
                    insideMargin = PaddingValues(14.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "应用范围",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.SemiBold,
                                color = MiuixTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "所属科目：$resolvedSubject",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.primary
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ScopeChoiceTile(
                                title = "仅当前方块",
                                subtitle = "只影响当前这一节",
                                selected = selectedScope == CourseBackgroundScope.INSTANCE,
                                onClick = { selectedScope = CourseBackgroundScope.INSTANCE },
                                modifier = Modifier.weight(1f)
                            )
                            ScopeChoiceTile(
                                title = "整个同类课程",
                                subtitle = "匹配同身份课程（$matchingGroupCount 节）",
                                selected = selectedScope == CourseBackgroundScope.GROUP,
                                onClick = { selectedScope = CourseBackgroundScope.GROUP },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        ScopeChoiceTile(
                            title = "应用到该科目的所有课程",
                            subtitle = "共享给科目「$resolvedSubject」下全部课程（$matchingSubjectCount 节），不改课程原始数据",
                            selected = selectedScope == CourseBackgroundScope.SUBJECT,
                            onClick = { selectedScope = CourseBackgroundScope.SUBJECT },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 5. Desktop Schedule Widget Sync Option + Independent Widget Crop Preview & Editor
                if (selectedMode != CourseBackgroundMode.DEFAULT) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(
                            color = MiuixTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SwitchPreference(
                                title = "同步到桌面组件",
                                summary = if (selectedMode == CourseBackgroundMode.GIF) {
                                    "桌面课程小组件静态展示动图首帧，支持独立裁切，保存后立即刷新"
                                } else {
                                    "将此背景同步至桌面课程小组件，支持独立裁切，保存后立即刷新"
                                },
                                checked = syncToWidget,
                                onCheckedChange = { syncToWidget = it },
                                startAction = {
                                    Icon(
                                        imageVector = Icons.Rounded.Widgets,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .padding(end = 12.dp)
                                            .size(20.dp)
                                    )
                                }
                            )

                            val canCustomizeWidgetCrop = syncToWidget && (hasConfirmedImage || hasConfirmedGif)
                            if (canCustomizeWidgetCrop) {
                                val effectiveWidgetLum = draftWidgetLuminance
                                    ?: if (selectedMode == CourseBackgroundMode.GIF) draftGifLuminance else draftLuminance
                                val effectiveWidgetVar = draftWidgetHighVariance
                                    ?: if (selectedMode == CourseBackgroundMode.GIF) draftGifHighVariance else draftHighVariance

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "桌面组件独立预览",
                                            style = MiuixTheme.textStyles.footnote1,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MiuixTheme.colorScheme.onSurface
                                        )
                                        val widgetBadgeText = draftWidgetCropParams?.let { wp ->
                                            buildString {
                                                append("已独立裁切 · ")
                                                append(wp.fillMode.label)
                                                if (wp.progressiveBlur) append(" · 渐进模糊")
                                            }
                                        } ?: "自动适配比例"
                                        MiuixTagBadge(
                                            text = widgetBadgeText,
                                            accent = if (draftWidgetCropParams != null) {
                                                MiuixTheme.colorScheme.primary
                                            } else {
                                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                                            }
                                        )
                                    }

                                    WidgetSlotBackgroundPreview(
                                        courseTitle = course.title,
                                        metaLine = widgetSampleMetaLine,
                                        widgetBitmap = draftWidgetPreviewBitmap,
                                        fallbackColor = defaultPalette.solidFill,
                                        widgetAspectRatio = widgetAspectRatio,
                                        meanLuminance = effectiveWidgetLum,
                                        isHighVariance = effectiveWidgetVar,
                                        scrimMode = widgetScrimMode,
                                        progressiveBlurWidth = widgetBlurWidth
                                    )

                                    val scrimModes = WidgetTextScrimMode.entries
                                    TabRowWithContour(
                                        tabs = listOf("渐变透明度", "渐进高斯模糊"),
                                        selectedTabIndex = scrimModes.indexOf(widgetScrimMode).coerceAtLeast(0),
                                        onTabSelected = { idx ->
                                            val chosen = scrimModes.getOrElse(idx) { WidgetTextScrimMode.GRADIENT_ALPHA }
                                            widgetScrimMode = chosen
                                            ScheduleWidgetSettings.setTextScrimMode(context, chosen)
                                            ScheduleWidgetProvider.clearRenderFingerprints()
                                            ScheduleWidgetProvider.refreshAllWidgets(context)
                                        }
                                    )

                                    if (widgetScrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "模糊遮罩宽度",
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MiuixTheme.colorScheme.onSurface
                                                )
                                                Text(
                                                    text = "${(widgetBlurWidth * 100f).roundToInt()}%",
                                                    fontSize = 11.5.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MiuixTheme.colorScheme.primary
                                                )
                                            }
                                            Slider(
                                                value = widgetBlurWidth,
                                                onValueChange = { raw ->
                                                    val snapped = (raw * 100f).roundToInt() / 100f
                                                    val clamped = ScheduleWidgetSettings.clampProgressiveBlurWidth(snapped)
                                                    if (clamped != widgetBlurWidth) {
                                                        widgetBlurWidth = clamped
                                                        ScheduleWidgetSettings.setProgressiveBlurWidth(context, clamped)
                                                        widgetBlurWidthEditTick++
                                                    }
                                                },
                                                valueRange = ScheduleWidgetSettings.MIN_PROGRESSIVE_BLUR_WIDTH..ScheduleWidgetSettings.MAX_PROGRESSIVE_BLUR_WIDTH
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Button(
                                            onClick = { openCropperForWidget() },
                                            enabled = !isDecodingImage && !isSaving,
                                            minHeight = 36.dp,
                                            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Crop,
                                                contentDescription = null,
                                                tint = MiuixTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(Modifier.width(5.dp))
                                            Text(
                                                text = "独立调整组件裁切",
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MiuixTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        if (draftWidgetCropParams != null) {
                                            SmallStepPill("重置组件") {
                                                draftWidgetCropParams = null
                                                draftWidgetLuminance = null
                                                draftWidgetHighVariance = null
                                                draftWidgetPreviewBitmap = null
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 6. Configuration Bar — single dedicated 「恢复默认」 button + 「取消」 + 「保存」
                val canSave = !isSaving && !isDecodingImage && when (selectedMode) {
                    CourseBackgroundMode.DEFAULT -> true
                    CourseBackgroundMode.SOLID -> true
                    CourseBackgroundMode.IMAGE -> hasConfirmedImage
                    CourseBackgroundMode.GIF -> hasConfirmedGif
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        text = "恢复默认",
                        enabled = !isSaving && !isDecodingImage,
                        onClick = { selectedMode = CourseBackgroundMode.DEFAULT },
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        text = "取消",
                        onClick = onCancel,
                        modifier = Modifier.weight(0.85f)
                    )
                    TextButton(
                        text = if (isSaving) "保存中…" else "保存",
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        enabled = canSave,
                        onClick = {
                            isSaving = true
                            when (selectedMode) {
                                CourseBackgroundMode.DEFAULT -> onSaveDefault(selectedScope)
                                CourseBackgroundMode.SOLID -> onSaveSolid(selectedScope, currentSolidHex, syncToWidget)
                                CourseBackgroundMode.IMAGE -> onSaveImage(
                                    selectedScope,
                                    draftOriginalSourceBitmap,
                                    draftCroppedBitmap,
                                    existingImageFile,
                                    existingIsSharedSource,
                                    draftLuminance,
                                    draftHighVariance,
                                    draftCropParams,
                                    syncToWidget,
                                    draftWidgetCropParams,
                                    draftWidgetLuminance,
                                    draftWidgetHighVariance
                                )
                                CourseBackgroundMode.GIF -> onSaveGif(
                                    selectedScope,
                                    draftGif,
                                    existingGifFile,
                                    draftGifLuminance,
                                    draftGifHighVariance,
                                    draftGifCropParams,
                                    didEditGifMainCrop,
                                    syncToWidget,
                                    draftWidgetCropParams,
                                    draftWidgetLuminance,
                                    draftWidgetHighVariance
                                )
                            }
                        },
                        modifier = Modifier.weight(1.05f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ScopeChoiceTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MiuixTheme.colorScheme.surface
    }
    val borderColor = if (selected) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.dividerLine
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(if (selected) 1.4.dp else 0.75.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        Text(
            text = subtitle,
            fontSize = 10.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Tactile horizontal tick-mark rotation dial allowing smooth continuous free-angle rotation
 * across `(-180°..+180°]` by dragging left/right, with gentle snap detents at `0° / ±90° / ±180°`.
 */
@Composable
private fun FreeRotationDial(
    angleDeg: Float,
    onAngleChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentAngle by rememberUpdatedState(angleDeg)
    val currentOnAngleChange by rememberUpdatedState(onAngleChange)
    val primaryColor = MiuixTheme.colorScheme.primary
    val tickColor = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surface)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var prevX = down.position.x
                    var rawAngle = currentAngle
                    // 1 full swipe across dial width covers ~120 degrees for fine precision
                    val degPerPx = 120f / size.width.coerceAtLeast(1).toFloat()

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val dx = change.position.x - prevX
                        prevX = change.position.x
                        change.consume()
                        if (abs(dx) > 0.1f) {
                            rawAngle = CourseBackgroundCropParams.normalizeAngleDeg(rawAngle - dx * degPerPx)
                            val snapped = snapNearCardinalAngle(rawAngle)
                            currentOnAngleChange(snapped)
                        }
                    }
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val pxPerDeg = w / 96f // visible window ~+-48 degrees centered on current angle

        val startTick = ((angleDeg - 54f) / 3f).toInt() * 3
        val endTick = ((angleDeg + 54f) / 3f).toInt() * 3

        for (deg in startTick..endTick step 3) {
            val delta = deg - angleDeg
            val x = cx + delta * pxPerDeg
            if (x < 6f || x > w - 6f) continue
            val normDist = (abs(x - cx) / (w * 0.5f)).coerceIn(0f, 1f)
            val edgeAlpha = (1f - normDist * normDist).coerceIn(0.12f, 1f)
            val normDeg = ((deg % 360) + 360) % 360
            val isCardinal = normDeg % 90 == 0
            val isMajor = normDeg % 15 == 0
            val tickH = when {
                isCardinal -> h * 0.54f
                isMajor -> h * 0.38f
                else -> h * 0.22f
            }
            val topY = (h - tickH) * 0.5f
            drawLine(
                color = (if (isCardinal) primaryColor else tickColor).copy(
                    alpha = (if (isCardinal) 0.90f else if (isMajor) 0.65f else 0.38f) * edgeAlpha
                ),
                start = Offset(x, topY),
                end = Offset(x, topY + tickH),
                strokeWidth = if (isCardinal) 2.dp.toPx() else if (isMajor) 1.4.dp.toPx() else 1.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Fixed center indicator needle
        drawLine(
            color = primaryColor,
            start = Offset(cx, 3.dp.toPx()),
            end = Offset(cx, h - 3.dp.toPx()),
            strokeWidth = 2.4.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

private fun snapNearCardinalAngle(rawAngle: Float): Float {
    val cardinals = floatArrayOf(0f, 90f, -90f, 180f)
    for (c in cardinals) {
        if (abs(rawAngle - c) <= 1.2f) return c
    }
    return rawAngle
}

/**
 * Interactive circular HSV Hue-Saturation wheel consuming drag gestures cleanly inside the
 * half-sheet without triggering vertical scroll or swipe-to-dismiss.
 */
@Composable
private fun ColorWheelPicker(
    hueDeg: Float,
    saturation: Float,
    brightness: Float,
    onHueSatChange: (hueDeg: Float, saturation: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentOnChange by rememberUpdatedState(onHueSatChange)
    val thumbColor = Color(CourseBackgroundMath.hsvToArgb(hueDeg, saturation, brightness))

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            fun updateFrom(pos: Offset) {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val radius = (minOf(size.width, size.height) * 0.5f).coerceAtLeast(1f)
                val dx = pos.x - cx
                val dy = pos.y - cy
                val dist = hypot(dx, dy)
                val sat = (dist / radius).coerceIn(0f, 1f)
                val angle = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
                val hue = ((angle % 360f) + 360f) % 360f
                currentOnChange(hue, sat)
            }

            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                updateFrom(down.position)
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        change.consume()
                        break
                    }
                    change.consume()
                    updateFrom(change.position)
                }
            }
        }
    ) {
        val radius = minOf(size.width, size.height) * 0.5f - 6.dp.toPx()
        val center = Offset(size.width * 0.5f, size.height * 0.5f)
        if (radius <= 1f) return@Canvas

        val hueColors = listOf(
            Color(0xFFFF0000),
            Color(0xFFFFFF00),
            Color(0xFF00FF00),
            Color(0xFF00FFFF),
            Color(0xFF0000FF),
            Color(0xFFFF00FF),
            Color(0xFFFF0000)
        )
        drawCircle(
            brush = Brush.sweepGradient(colors = hueColors, center = center),
            radius = radius,
            center = center
        )
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White,
                    0.96f to Color.Transparent
                ),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )
        drawCircle(
            color = Color.Black.copy(alpha = 0.12f),
            radius = radius,
            center = center,
            style = Stroke(width = 1.dp.toPx())
        )

        val rad = hueDeg * (PI / 180.0)
        val tx = center.x + (cos(rad) * saturation * radius).toFloat()
        val ty = center.y + (sin(rad) * saturation * radius).toFloat()
        val thumbCenter = Offset(tx, ty)

        drawCircle(
            color = Color.Black.copy(alpha = 0.28f),
            radius = 11.dp.toPx(),
            center = thumbCenter + Offset(0f, 1.dp.toPx())
        )
        drawCircle(
            color = Color.White,
            radius = 10.dp.toPx(),
            center = thumbCenter
        )
        drawCircle(
            color = thumbColor,
            radius = 7.5.dp.toPx(),
            center = thumbCenter
        )
    }
}

/**
 * Clean MIUIX-styled capsule gradient bar used for solid-color brightness control.
 */
@Composable
private fun MiuixGradientSliderBar(
    fraction: Float,
    startColor: Color,
    endColor: Color,
    onFractionChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentOnChange by rememberUpdatedState(onFractionChange)
    val clamped = fraction.coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp)
            .pointerInput(Unit) {
                fun updateX(x: Float) {
                    val pad = 12.dp.toPx()
                    val span = (size.width - pad * 2f).coerceAtLeast(1f)
                    currentOnChange(((x - pad) / span).coerceIn(0f, 1f))
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    updateX(down.position.x)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        change.consume()
                        updateX(change.position.x)
                    }
                }
            }
    ) {
        val trackHeight = 14.dp.toPx()
        val pad = 12.dp.toPx()
        val trackTop = (size.height - trackHeight) * 0.5f
        val trackWidth = (size.width - pad * 2f).coerceAtLeast(1f)
        val corner = trackHeight * 0.5f

        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = listOf(startColor, endColor),
                startX = pad,
                endX = pad + trackWidth
            ),
            topLeft = Offset(pad, trackTop),
            size = Size(trackWidth, trackHeight),
            cornerRadius = CornerRadius(corner, corner)
        )
        drawRoundRect(
            color = Color.Black.copy(alpha = 0.12f),
            topLeft = Offset(pad, trackTop),
            size = Size(trackWidth, trackHeight),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = 0.8.dp.toPx())
        )

        val thumbX = pad + trackWidth * clamped
        val thumbCenter = Offset(thumbX, size.height * 0.5f)
        drawCircle(
            color = Color.Black.copy(alpha = 0.24f),
            radius = 10.5.dp.toPx(),
            center = thumbCenter + Offset(0f, 1.dp.toPx())
        )
        drawCircle(
            color = Color.White,
            radius = 9.5.dp.toPx(),
            center = thumbCenter
        )
        drawCircle(
            color = endColor,
            radius = 5.5.dp.toPx(),
            center = thumbCenter
        )
    }
}

/**
 * Interactive inline course-aspect-ratio cropper with continuous free-angle rotation, pinch zoom,
 * and drag pan using [CourseBackgroundMath.computeFreeRotatedCropGeometry] 1:1 with Bitmap export
 * -> zero black corners, zero transparent edges, and exact preview-to-output parity.
 */
@Composable
private fun InlineCourseImageCropper(
    sourceBitmap: Bitmap,
    courseTitle: String,
    courseMetaPreview: String = "",
    targetAspectRatio: Float,
    isWidgetTarget: Boolean = false,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
    rotationDeg: Float,
    fillMode: CourseBackgroundFillMode = CourseBackgroundFillMode.REPEAT,
    progressiveBlur: Boolean = true,
    onTransformChange: (scale: Float, offsetX: Float, offsetY: Float, rotationDeg: Float) -> Unit
) {
    if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
        return
    }
    val imageBitmap = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
    val currentScale by rememberUpdatedState(scale)
    val currentOx by rememberUpdatedState(offsetX)
    val currentOy by rememberUpdatedState(offsetY)
    val currentRot by rememberUpdatedState(rotationDeg)
    val currentOnTransform by rememberUpdatedState(onTransformChange)
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(248.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF121419))
    ) {
        val stageW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val stageH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val safeAspect = targetAspectRatio.coerceIn(0.32f, 8.0f)

        val maxCropH = stageH * 0.84f
        val maxCropW = stageW * if (isWidgetTarget) 0.90f else 0.84f
        val cropW: Float
        val cropH: Float
        if (maxCropH * safeAspect <= maxCropW) {
            cropH = maxCropH
            cropW = cropH * safeAspect
        } else {
            cropW = maxCropW
            cropH = cropW / safeAspect
        }
        val cropLeft = (stageW - cropW) * 0.5f
        val cropTop = (stageH - cropH) * 0.5f
        val cropCenterX = cropLeft + cropW * 0.5f
        val cropCenterY = cropTop + cropH * 0.5f

        val liveGeom = remember(sourceBitmap, cropW, cropH, rotationDeg, scale, offsetX, offsetY) {
            CourseBackgroundMath.computeFreeRotatedCropGeometry(
                sourceWidth = sourceBitmap.width,
                sourceHeight = sourceBitmap.height,
                viewportWidth = cropW,
                viewportHeight = cropH,
                rotationDeg = rotationDeg,
                userScale = scale,
                offsetX = offsetX,
                offsetY = offsetY
            )
        }
        val (spanBucket, spanScale) = remember(liveGeom, cropW, cropH, progressiveBlur) {
            if (progressiveBlur) {
                CourseBackgroundEdgeBlurEngine.computeDynamicSpanBucket(liveGeom, cropW, cropH)
            } else {
                0 to 0.78f
            }
        }
        var edgeBlurBackdrop by remember(sourceBitmap) { mutableStateOf<ExtendedBlurBackdrop?>(null) }
        DisposableEffect(sourceBitmap) {
            onDispose {
                // Drop temporary backdrop reference without synchronously recycling it while RenderThread
                // may still be rasterizing the final frame or AnimatedContent exit transition.
                edgeBlurBackdrop = null
            }
        }
        LaunchedEffect(sourceBitmap, fillMode, progressiveBlur, spanBucket) {
            if (progressiveBlur && !sourceBitmap.isRecycled) {
                val next = CourseBackgroundEdgeBlurEngine.buildTemporaryCropperBackdrop(
                    sourceBitmap = sourceBitmap,
                    fillMode = fillMode,
                    gradientSpanScale = spanScale
                )
                edgeBlurBackdrop = next
            } else {
                edgeBlurBackdrop = null
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(sourceBitmap, safeAspect, stageW, stageH) {
                    detectTransformGestures { _, pan, zoom, rotationDelta ->
                        val nextRot = CourseBackgroundCropParams.normalizeAngleDeg(currentRot + rotationDelta)
                        val nextScale = (currentScale * zoom).coerceIn(
                            CourseBackgroundCropParams.MIN_SCALE,
                            CourseBackgroundCropParams.MAX_SCALE
                        )

                        val prevGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
                            sourceWidth = sourceBitmap.width,
                            sourceHeight = sourceBitmap.height,
                            viewportWidth = cropW,
                            viewportHeight = cropH,
                            rotationDeg = currentRot,
                            userScale = currentScale,
                            offsetX = currentOx,
                            offsetY = currentOy
                        )
                        val nextGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
                            sourceWidth = sourceBitmap.width,
                            sourceHeight = sourceBitmap.height,
                            viewportWidth = cropW,
                            viewportHeight = cropH,
                            rotationDeg = nextRot,
                            userScale = nextScale,
                            offsetX = 0f,
                            offsetY = 0f
                        )

                        val (localPanX, localPanY) = CourseBackgroundMath.screenDeltaToLocalDelta(
                            screenDx = pan.x,
                            screenDy = pan.y,
                            rotationDeg = nextRot
                        )
                        val nextOx = if (nextGeom.maxLocalShiftX > 0.5f) {
                            ((prevGeom.localShiftX + localPanX) / nextGeom.maxLocalShiftX).coerceIn(-1f, 1f)
                        } else {
                            0f
                        }
                        val nextOy = if (nextGeom.maxLocalShiftY > 0.5f) {
                            ((prevGeom.localShiftY + localPanY) / nextGeom.maxLocalShiftY).coerceIn(-1f, 1f)
                        } else {
                            0f
                        }
                        currentOnTransform(nextScale, nextOx, nextOy, nextRot)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (sourceBitmap.isRecycled || sourceBitmap.width <= 0 || sourceBitmap.height <= 0) {
                    return@Canvas
                }
                val geom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
                    sourceWidth = sourceBitmap.width,
                    sourceHeight = sourceBitmap.height,
                    viewportWidth = cropW,
                    viewportHeight = cropH,
                    rotationDeg = rotationDeg,
                    userScale = scale,
                    offsetX = offsetX,
                    offsetY = offsetY
                )

                if (!progressiveBlur) {
                    // Direct crisp tiling: REPEAT (1234-1234-1234) or MIRROR (4321-1234-4321), 1:1 with BitmapShader
                    val halfDiag = hypot(size.width, size.height) * 0.5f
                    val dw = geom.displayWidth.coerceAtLeast(1f)
                    val dh = geom.displayHeight.coerceAtLeast(1f)
                    val dispWInt = dw.roundToInt().coerceAtLeast(1)
                    val dispHInt = dh.roundToInt().coerceAtLeast(1)
                    val minTx = floor((-halfDiag - geom.localShiftX + dw * 0.5f) / dw).toInt().coerceIn(-5, 0)
                    val maxTx = ceil((halfDiag - geom.localShiftX - dw * 0.5f) / dw).toInt().coerceIn(0, 5)
                    val minTy = floor((-halfDiag - geom.localShiftY + dh * 0.5f) / dh).toInt().coerceIn(-5, 0)
                    val maxTy = ceil((halfDiag - geom.localShiftY - dh * 0.5f) / dh).toInt().coerceIn(0, 5)
                    val useMirror = fillMode == CourseBackgroundFillMode.MIRROR
                    withTransform({
                        translate(left = cropCenterX, top = cropCenterY)
                        rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                        translate(
                            left = geom.localShiftX - dw * 0.5f,
                            top = geom.localShiftY - dh * 0.5f
                        )
                    }) {
                        for (ty in minTy..maxTy) {
                            val oy = (ty * dh).roundToInt()
                            val flipY = useMirror && ((ty and 1) != 0)
                            for (tx in minTx..maxTx) {
                                val ox = (tx * dw).roundToInt()
                                val flipX = useMirror && ((tx and 1) != 0)
                                if (flipX || flipY) {
                                    withTransform({
                                        scale(
                                            scaleX = if (flipX) -1f else 1f,
                                            scaleY = if (flipY) -1f else 1f,
                                            pivot = Offset(ox + dispWInt * 0.5f, oy + dispHInt * 0.5f)
                                        )
                                    }) {
                                        drawImage(
                                            image = imageBitmap,
                                            dstOffset = IntOffset(ox, oy),
                                            dstSize = IntSize(dispWInt, dispHInt)
                                        )
                                    }
                                } else {
                                    drawImage(
                                        image = imageBitmap,
                                        dstOffset = IntOffset(ox, oy),
                                        dstSize = IntSize(dispWInt, dispHInt)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Layer 1: Live temporary progressive Gaussian blur over active tiling base (REPEAT or MIRROR)
                    val blurBg = edgeBlurBackdrop?.takeIf { !it.androidBitmap.isRecycled }
                    if (blurBg != null) {
                        val extImg = blurBg.composeImage
                        val stageCoverScale = maxOf(
                            size.width / extImg.width.coerceAtLeast(1).toFloat(),
                            size.height / extImg.height.coerceAtLeast(1).toFloat()
                        ) * 1.2f
                        val ambW = (extImg.width * stageCoverScale).roundToInt().coerceAtLeast(1)
                        val ambH = (extImg.height * stageCoverScale).roundToInt().coerceAtLeast(1)
                        drawImage(
                            image = extImg,
                            dstOffset = IntOffset(((size.width - ambW) * 0.5f).roundToInt(), ((size.height - ambH) * 0.5f).roundToInt()),
                            dstSize = IntSize(ambW, ambH)
                        )
                        val extW = (geom.displayWidth * (1f + 2f * blurBg.padFractionX)).roundToInt().coerceAtLeast(1)
                        val extH = (geom.displayHeight * (1f + 2f * blurBg.padFractionY)).roundToInt().coerceAtLeast(1)
                        withTransform({
                            translate(left = cropCenterX, top = cropCenterY)
                            rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                            translate(
                                left = geom.localShiftX - extW * 0.5f,
                                top = geom.localShiftY - extH * 0.5f
                            )
                        }) {
                            drawImage(
                                image = extImg,
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize(extW, extH)
                            )
                        }
                    }

                    // Layer 2: Crisp unblurred original subject
                    withTransform({
                        translate(left = cropCenterX, top = cropCenterY)
                        rotate(degrees = geom.rotationDeg, pivot = Offset.Zero)
                        translate(
                            left = geom.localShiftX - geom.displayWidth * 0.5f,
                            top = geom.localShiftY - geom.displayHeight * 0.5f
                        )
                    }) {
                        drawImage(
                            image = imageBitmap,
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(
                                geom.displayWidth.roundToInt().coerceAtLeast(1),
                                geom.displayHeight.roundToInt().coerceAtLeast(1)
                            )
                        )
                    }
                }

                // Outer dimmed framing mask
                val maskColor = Color.Black.copy(alpha = 0.62f)
                drawRect(maskColor, Offset(0f, 0f), Size(size.width, cropTop))
                drawRect(maskColor, Offset(0f, cropTop + cropH), Size(size.width, (size.height - cropTop - cropH).coerceAtLeast(0f)))
                drawRect(maskColor, Offset(0f, cropTop), Size(cropLeft, cropH))
                drawRect(maskColor, Offset(cropLeft + cropW, cropTop), Size((size.width - cropLeft - cropW).coerceAtLeast(0f), cropH))

                // Rule-of-thirds composition guides
                val guideColor = Color.White.copy(alpha = 0.28f)
                val strokeThin = 0.8.dp.toPx()
                for (i in 1..2) {
                    val gx = cropLeft + cropW * (i / 3f)
                    drawLine(guideColor, Offset(gx, cropTop), Offset(gx, cropTop + cropH), strokeThin)
                    val gy = cropTop + cropH * (i / 3f)
                    drawLine(guideColor, Offset(cropLeft, gy), Offset(cropLeft + cropW, gy), strokeThin)
                }

                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(cropLeft, cropTop),
                    size = Size(cropW, cropH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    style = Stroke(width = 1.6.dp.toPx())
                )
            }

            val cropLeftDp = with(density) { cropLeft.toDp() }
            val cropTopDp = with(density) { cropTop.toDp() }
            val cropWidthDp = with(density) { cropW.toDp() }
            val cropHeightDp = with(density) { cropH.toDp() }
            if (isWidgetTarget) {
                Box(
                    modifier = Modifier
                        .padding(start = cropLeftDp, top = cropTopDp)
                        .width(cropWidthDp)
                        .height(cropHeightDp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            Brush.horizontalGradient(
                                colorStops = arrayOf(
                                    0.00f to Color(0x990A0D12),
                                    0.32f to Color(0x780A0D12),
                                    0.58f to Color(0x360A0D12),
                                    0.85f to Color.Transparent,
                                    1.00f to Color.Transparent
                                )
                            )
                        )
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(22.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.90f))
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = courseTitle,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (courseMetaPreview.isNotBlank()) {
                                Text(
                                    text = courseMetaPreview,
                                    fontSize = 9.sp,
                                    lineHeight = 11.sp,
                                    color = Color.White.copy(alpha = 0.88f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .padding(start = cropLeftDp + 5.dp, top = cropTopDp + 5.dp)
                        .width((cropWidthDp - 10.dp).coerceAtLeast(24.dp))
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.34f))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = courseTitle,
                        fontSize = 9.5.sp,
                        lineHeight = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Live horizontal desktop schedule widget course-slot preview inside [CourseBackgroundConfigSheet]
 * matching the exact left-to-right fading readability scrim and streamlined 2-line layout rendered
 * by [ScheduleWidgetProvider].
 */
@Composable
private fun WidgetSlotBackgroundPreview(
    courseTitle: String,
    metaLine: String,
    widgetBitmap: ImageBitmap?,
    fallbackColor: Color,
    widgetAspectRatio: Float,
    meanLuminance: Float,
    isHighVariance: Boolean,
    scrimMode: WidgetTextScrimMode = WidgetTextScrimMode.GRADIENT_ALPHA,
    progressiveBlurWidth: Float = ScheduleWidgetSettings.DEFAULT_PROGRESSIVE_BLUR_WIDTH
) {
    val safeAspect = widgetAspectRatio.coerceIn(2.2f, 6.0f)
    val adaptive = remember(meanLuminance, isHighVariance) {
        CourseBackgroundMath.adaptiveTextStyleForImage(meanLuminance, isHighVariance)
    }
    val scrimSpec = remember(meanLuminance, isHighVariance) {
        CourseBackgroundMath.widgetHorizontalScrimSpec(meanLuminance, isHighVariance)
    }
    val colorStops = remember(scrimSpec) {
        scrimSpec.stopPositions.zip(scrimSpec.stopColors).toTypedArray()
    }
    var progressiveBlurPreview by remember(widgetBitmap, scrimMode, meanLuminance, isHighVariance) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(widgetBitmap, scrimMode, progressiveBlurWidth, meanLuminance, isHighVariance) {
        if (scrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR && widgetBitmap != null) {
            progressiveBlurPreview = withContext(Dispatchers.Default) {
                runCatching {
                    val srcAndroid = widgetBitmap.asAndroidBitmap()
                    if (srcAndroid.isRecycled || srcAndroid.width <= 0 || srcAndroid.height <= 0) {
                        return@runCatching null
                    }
                    val copy = srcAndroid.copy(Bitmap.Config.ARGB_8888, true) ?: return@runCatching null
                    CourseBackgroundEdgeBlurEngine.applyHorizontalProgressiveBlurToBitmap(
                        bitmap = copy,
                        meanLuminance = meanLuminance,
                        isHighVariance = isHighVariance,
                        widthFraction = progressiveBlurWidth
                    )
                    copy.asImageBitmap()
                }.getOrNull()
            }
        } else {
            progressiveBlurPreview = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(safeAspect)
            .clip(RoundedCornerShape(10.dp))
            .background(fallbackColor)
            .border(0.75.dp, MiuixTheme.colorScheme.dividerLine, RoundedCornerShape(10.dp))
    ) {
        val displayedBitmap = if (scrimMode == WidgetTextScrimMode.PROGRESSIVE_BLUR) {
            progressiveBlurPreview ?: widgetBitmap
        } else {
            widgetBitmap
        }
        val safeDisplayedBitmap = displayedBitmap?.takeIf { img ->
            runCatching {
                val bmp = img.asAndroidBitmap()
                !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
            }.getOrDefault(false)
        }
        if (safeDisplayedBitmap != null) {
            Image(
                bitmap = safeDisplayedBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (scrimMode == WidgetTextScrimMode.GRADIENT_ALPHA) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.horizontalGradient(colorStops = colorStops))
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(22.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (widgetBitmap != null) adaptive.examBarColor else Color.White.copy(alpha = 0.88f))
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = courseTitle,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (widgetBitmap != null) adaptive.titleColor else Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (metaLine.isNotBlank()) {
                    Text(
                        text = metaLine,
                        fontSize = 9.5.sp,
                        lineHeight = 12.sp,
                        color = if (widgetBitmap != null) adaptive.subtitleColor else Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Real-time course block preview rendered inside [CourseBackgroundConfigSheet] using the exact
 * same lightweight readability scrim, animated GIF player, and adaptive WCAG ink as the schedule grid.
 */
@Composable
fun CourseBlockBackgroundPreview(
    course: CourseItem,
    mode: CourseBackgroundMode,
    defaultPalette: CourseColorStyle,
    solidArgb: Int,
    imageBitmap: ImageBitmap?,
    gifAsset: DecodedGifAsset? = null,
    gifCropParams: CourseBackgroundCropParams = CourseBackgroundCropParams(),
    imageLuminance: Float,
    imageHighVariance: Boolean,
    modifier: Modifier = Modifier
) {
    val isExam = course.eventType == ScheduleEventType.EXAM
    val shape = RoundedCornerShape(6.dp)

    val adaptiveStyle: AdaptiveBlockTextStyle? = when (mode) {
        CourseBackgroundMode.DEFAULT -> null
        CourseBackgroundMode.SOLID -> CourseBackgroundMath.adaptiveTextStyleForSolid(solidArgb)
        CourseBackgroundMode.IMAGE -> if (imageBitmap != null) {
            CourseBackgroundMath.adaptiveTextStyleForImage(imageLuminance, imageHighVariance)
        } else {
            null
        }
        CourseBackgroundMode.GIF -> if (gifAsset?.firstFrame != null) {
            CourseBackgroundMath.adaptiveTextStyleForImage(imageLuminance, imageHighVariance)
        } else {
            null
        }
    }

    val titleColor = adaptiveStyle?.titleColor ?: defaultPalette.solidTitle
    val subtitleColor = adaptiveStyle?.subtitleColor ?: defaultPalette.solidSubtitle
    val teacherColor = adaptiveStyle?.teacherColor ?: defaultPalette.solidSubtitle.copy(alpha = 0.85f)
    val examBarColor = adaptiveStyle?.examBarColor ?: Color.White.copy(alpha = 0.85f)
    val textShadow = if ((mode == CourseBackgroundMode.IMAGE || mode == CourseBackgroundMode.GIF) && adaptiveStyle != null) {
        Shadow(
            color = adaptiveStyle.shadowColor,
            offset = Offset(0f, 1f),
            blurRadius = 3f
        )
    } else {
        null
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                when (mode) {
                    CourseBackgroundMode.SOLID -> Color(solidArgb)
                    else -> defaultPalette.solidFill
                }
            )
    ) {
        if (mode == CourseBackgroundMode.IMAGE && imageBitmap != null && adaptiveStyle != null) {
            CourseBlockImageBackdrop(
                imageBitmap = imageBitmap,
                adaptiveStyle = adaptiveStyle,
                modifier = Modifier.fillMaxSize()
            )
        } else if (mode == CourseBackgroundMode.GIF && gifAsset != null && adaptiveStyle != null) {
            CourseBlockGifBackdrop(
                slotKey = "preview_${course.id}_${gifAsset.fileName}",
                gifAsset = gifAsset,
                adaptiveStyle = adaptiveStyle,
                isPageVisible = true,
                cropParams = gifCropParams,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(modifier = Modifier.fillMaxSize()) {
            if (isExam) {
                Box(
                    modifier = Modifier
                        .width(2.5.dp)
                        .fillMaxHeight()
                        .background(examBarColor)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = course.title,
                    style = TextStyle(
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        shadow = textShadow
                    ),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                if (course.location.isNotBlank()) {
                    Text(
                        text = course.location,
                        style = TextStyle(
                            fontSize = 8.5.sp,
                            lineHeight = 10.5.sp,
                            color = subtitleColor,
                            shadow = textShadow
                        ),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (course.teacher.isNotBlank()) {
                    Text(
                        text = course.teacher,
                        style = TextStyle(
                            fontSize = 8.sp,
                            lineHeight = 10.sp,
                            color = teacherColor,
                            shadow = textShadow
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
