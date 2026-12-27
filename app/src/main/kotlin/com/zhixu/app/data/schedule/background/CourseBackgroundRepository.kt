package com.zhixu.app.data.schedule.background

import android.content.Context
import android.graphics.Bitmap
import com.zhixu.app.data.homework.CourseSubjectCategoryEntity
import com.zhixu.app.data.homework.HomeworkDatabase
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.homework.toEntity
import com.zhixu.app.data.schedule.CourseSubjectClassifier
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CoursePalette
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import com.zhixu.app.feature.schedule.widget.WidgetRefreshTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Independent repository managing persisted custom course-block backgrounds (`course_block_backgrounds`
 * Room table + `filesDir/course_backgrounds/` image/GIF files).
 *
 * Completely decoupled from course records and schedule sync so user customizations survive
 * recompositions, restarts, week switches, and remote timetable syncs cleanly.
 * Automatically triggers an immediate desktop schedule widget refresh whenever a background
 * configuration changes.
 */
class CourseBackgroundRepository private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val db = HomeworkDatabase.getInstance(appContext)
    private val dao = db.courseBackgroundDao()
    private val subjectDao = db.courseSubjectDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _backgrounds = MutableStateFlow<Map<String, CourseBlockBackground>>(emptyMap())
    val backgrounds: StateFlow<Map<String, CourseBlockBackground>> = _backgrounds.asStateFlow()

    private val _subjectCategories = MutableStateFlow<Map<String, String>>(emptyMap())
    val subjectCategories: StateFlow<Map<String, String>> = _subjectCategories.asStateFlow()

    private val _manualSubjectOverrideKeys = MutableStateFlow<Set<String>>(emptySet())
    val manualSubjectOverrideKeys: StateFlow<Set<String>> = _manualSubjectOverrideKeys.asStateFlow()

    init {
        scope.launch {
            dao.observeAll().collect { entities ->
                val map = LinkedHashMap<String, CourseBlockBackground>(entities.size)
                for (entity in entities) {
                    val domain = entity.toDomain()
                    map[domain.targetKey] = domain
                }
                _backgrounds.value = map
            }
        }
        scope.launch {
            subjectDao.observeAll().collect { entities ->
                val map = LinkedHashMap<String, String>(entities.size)
                val manualKeys = LinkedHashSet<String>()
                for (entity in entities) {
                    if (entity.subjectCategory.isNotBlank()) {
                        map[entity.groupKey] = entity.subjectCategory
                        if (entity.isManualOverride == 1) {
                            manualKeys.add(entity.groupKey)
                        }
                    }
                }
                _subjectCategories.value = map
                _manualSubjectOverrideKeys.value = manualKeys
            }
        }
    }

    /**
     * Independently persists resolved subject classifications for all known courses into
     * `course_subject_categories`:
     * - Strictly preserves `isManualOverride == 1` user choices across refreshes and re-imports.
     * - Automatically refreshes non-manual (`isManualOverride == 0`) rows whenever academic-system
     *   metadata or improved classification yields a different subject (preventing stale "其他").
     */
    suspend fun syncAutoSubjectCategories(courses: List<CourseItem>) = withContext(Dispatchers.IO) {
        if (courses.isEmpty()) return@withContext
        runCatching {
            val existing = subjectDao.getAll().associateBy { it.groupKey }
            val toUpsert = mutableListOf<CourseSubjectCategoryEntity>()
            val seenGroups = HashSet<String>()
            val now = System.currentTimeMillis()
            for (course in courses) {
                val gk = CourseBackgroundIdentity.groupKey(course)
                if (!seenGroups.add(gk)) continue
                val existingRow = existing[gk]
                if (existingRow != null && existingRow.isManualOverride == 1 && existingRow.subjectCategory.isNotBlank()) {
                    // Never clobber explicit user manual overrides
                    continue
                }
                val resolved = CourseSubjectClassifier.resolveDetailed(course).category
                if (existingRow != null && existingRow.subjectCategory == resolved) {
                    continue
                }
                toUpsert.add(
                    CourseSubjectCategoryEntity(
                        groupKey = gk,
                        subjectCategory = resolved,
                        isManualOverride = 0,
                        updatedAt = now
                    )
                )
            }
            if (toUpsert.isNotEmpty()) {
                subjectDao.upsertAll(toUpsert)
            }
        }
    }

    /** Manually overrides a course group's persisted subject classification. */
    suspend fun updateSubjectCategory(course: CourseItem, subjectCategory: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = subjectCategory.trim().ifBlank { CourseSubjectClassifier.resolveDetailed(course).category }
                val gk = CourseBackgroundIdentity.groupKey(course)
                subjectDao.upsert(
                    CourseSubjectCategoryEntity(
                        groupKey = gk,
                        subjectCategory = clean,
                        isManualOverride = 1,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                notifyScheduleWidgetsImmediately()
            }
        }

    /** Clears a manual override and restores automatic / academic-system subject classification. */
    suspend fun resetSubjectCategoryToAuto(course: CourseItem): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val gk = CourseBackgroundIdentity.groupKey(course)
                val autoResolved = CourseSubjectClassifier.resolveDetailed(course).category
                subjectDao.upsert(
                    CourseSubjectCategoryEntity(
                        groupKey = gk,
                        subjectCategory = autoResolved,
                        isManualOverride = 0,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                notifyScheduleWidgetsImmediately()
                autoResolved
            }
        }

    private fun resolveTargetKey(course: CourseItem, applyScope: CourseBackgroundScope): String = when (applyScope) {
        CourseBackgroundScope.INSTANCE -> CourseBackgroundIdentity.instanceKey(course)
        CourseBackgroundScope.GROUP -> CourseBackgroundIdentity.groupKey(course)
        CourseBackgroundScope.SUBJECT -> CourseBackgroundIdentity.subjectKey(course, _subjectCategories.value)
    }

    private suspend fun clearLowerOverridesForScope(
        course: CourseItem,
        applyScope: CourseBackgroundScope,
        preservedFileName: String?,
        oldFilesOut: MutableSet<String>
    ) {
        val instKey = CourseBackgroundIdentity.instanceKey(course)
        val grpKey = CourseBackgroundIdentity.groupKey(course)
        when (applyScope) {
            CourseBackgroundScope.INSTANCE -> Unit
            CourseBackgroundScope.GROUP -> {
                dao.getByTargetKey(instKey)?.imageFileName
                    ?.takeIf { it != preservedFileName }
                    ?.let { oldFilesOut.add(it) }
                dao.deleteByTargetKey(instKey)
            }
            CourseBackgroundScope.SUBJECT -> {
                dao.getByTargetKey(instKey)?.imageFileName
                    ?.takeIf { it != preservedFileName }
                    ?.let { oldFilesOut.add(it) }
                dao.getByTargetKey(grpKey)?.imageFileName
                    ?.takeIf { it != preservedFileName }
                    ?.let { oldFilesOut.add(it) }
                dao.deleteByTargetKey(instKey)
                dao.deleteByTargetKey(grpKey)
            }
        }
    }

    /**
     * Saves a custom solid-color background for either the selected [course] instance or its
     * entire stable course group.
     */
    suspend fun saveSolidBackground(
        course: CourseItem,
        applyScope: CourseBackgroundScope,
        colorHex: String,
        syncToWidget: Boolean = false
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedHex = CoursePalette.normalizeHex(colorHex)
                ?: throw IllegalArgumentException("无效的颜色值：$colorHex")
            val targetKey = resolveTargetKey(course, applyScope)

            val oldFiles = mutableSetOf<String>()
            dao.getByTargetKey(targetKey)?.imageFileName?.let { oldFiles.add(it) }
            clearLowerOverridesForScope(course, applyScope, preservedFileName = null, oldFilesOut = oldFiles)

            val config = CourseBlockBackground(
                targetKey = targetKey,
                scope = applyScope,
                mode = CourseBackgroundMode.SOLID,
                colorHex = normalizedHex,
                imageFileName = null,
                syncToWidget = syncToWidget,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsert(config.toEntity())
            cleanupUnreferencedImages(oldFiles)
            notifyScheduleWidgetsImmediately()
        }
    }

    /**
     * Persists a static image background with ONE shared original image file on disk and
     * completely independent crop parameters for main page ([cropParams]) and desktop widget
     * ([widgetCropParams]).
     */
    suspend fun saveImageBackground(
        course: CourseItem,
        applyScope: CourseBackgroundScope,
        newSourceBitmap: Bitmap?,
        croppedBitmap: Bitmap?,
        existingImageFileName: String?,
        existingIsSharedSource: Boolean,
        existingLuminance: Float,
        existingHighVariance: Boolean,
        cropParams: CourseBackgroundCropParams,
        syncToWidget: Boolean = false,
        widgetCropParams: CourseBackgroundCropParams? = null,
        widgetLuminance: Float? = null,
        widgetHighVariance: Boolean? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val targetKey = resolveTargetKey(course, applyScope)

            val normMainCrop = cropParams.normalized()
            val savedFileName: String
            val meanLum: Float
            val highVar: Boolean
            val isSharedSource: Boolean

            when {
                newSourceBitmap != null -> {
                    // Persist ONE shared original source file on disk (no duplicate storage)
                    val persisted = CourseBackgroundImageStore.persistSharedSourceBitmap(
                        context = appContext,
                        sourceBitmap = newSourceBitmap,
                        mainCropParams = normMainCrop,
                        preCroppedMainBitmap = croppedBitmap
                    )
                    savedFileName = persisted.fileName
                    meanLum = persisted.meanLuminance
                    highVar = persisted.isHighVariance
                    isSharedSource = true
                }
                !existingImageFileName.isNullOrBlank() && existingIsSharedSource -> {
                    // Reuse the exact same shared original file on disk; only update crop params & warm cache
                    savedFileName = existingImageFileName
                    isSharedSource = true
                    if (croppedBitmap != null && !croppedBitmap.isRecycled) {
                        val sampled = CourseBackgroundImageStore.sampleBitmapLuminance(croppedBitmap)
                        meanLum = sampled.meanLuminance
                        highVar = sampled.isHighVariance
                        CourseBackgroundImageStore.warmSharedCropCache(savedFileName, normMainCrop, croppedBitmap)
                    } else {
                        meanLum = existingLuminance.coerceIn(0f, 1f)
                        highVar = existingHighVariance
                    }
                }
                croppedBitmap != null -> {
                    // Legacy pre-cropped image being re-cropped on main page
                    val persisted = CourseBackgroundImageStore.persistCroppedBitmap(appContext, croppedBitmap)
                    savedFileName = persisted.fileName
                    meanLum = persisted.meanLuminance
                    highVar = persisted.isHighVariance
                    isSharedSource = false
                }
                else -> {
                    savedFileName = existingImageFileName?.takeIf { it.isNotBlank() }
                        ?: throw IllegalArgumentException("请先选择并裁剪背景图片")
                    meanLum = existingLuminance.coerceIn(0f, 1f)
                    highVar = existingHighVariance
                    isSharedSource = existingIsSharedSource
                }
            }

            val oldFiles = mutableSetOf<String>()
            dao.getByTargetKey(targetKey)?.imageFileName
                ?.takeIf { it != savedFileName }
                ?.let { oldFiles.add(it) }

            clearLowerOverridesForScope(course, applyScope, preservedFileName = savedFileName, oldFilesOut = oldFiles)

            val config = CourseBlockBackground(
                targetKey = targetKey,
                scope = applyScope,
                mode = CourseBackgroundMode.IMAGE,
                colorHex = null,
                imageFileName = savedFileName,
                cropParams = normMainCrop,
                imageLuminance = meanLum,
                imageHighVariance = highVar,
                syncToWidget = syncToWidget,
                isSharedSource = isSharedSource,
                widgetCropParams = widgetCropParams?.normalized(),
                widgetImageLuminance = widgetLuminance?.coerceIn(0f, 1f),
                widgetImageHighVariance = widgetHighVariance,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsert(config.toEntity())
            cleanupUnreferencedImages(oldFiles)
            notifyScheduleWidgetsImmediately()
        }
    }

    /**
     * Persists an animated GIF background (preserving original animated GIF file in local storage)
     * for either the single instance or entire stable course group, alongside optional independent
     * desktop-widget crop parameters for its static frame 0 preview.
     */
    suspend fun saveGifBackground(
        course: CourseItem,
        applyScope: CourseBackgroundScope,
        gifDraft: GifPreviewDraft?,
        existingGifFileName: String?,
        existingLuminance: Float,
        existingHighVariance: Boolean,
        cropParams: CourseBackgroundCropParams = CourseBackgroundCropParams(),
        syncToWidget: Boolean = false,
        widgetCropParams: CourseBackgroundCropParams? = null,
        widgetLuminance: Float? = null,
        widgetHighVariance: Boolean? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val targetKey = resolveTargetKey(course, applyScope)

            val savedFileName: String
            val meanLum: Float
            val highVar: Boolean
            if (gifDraft != null) {
                val persisted = CourseBackgroundGifEngine.persistGifDraft(appContext, gifDraft)
                savedFileName = persisted.fileName
                meanLum = existingLuminance.coerceIn(0f, 1f)
                highVar = existingHighVariance
            } else {
                savedFileName = existingGifFileName?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("请先选择 GIF 动图")
                meanLum = existingLuminance.coerceIn(0f, 1f)
                highVar = existingHighVariance
            }

            val oldFiles = mutableSetOf<String>()
            dao.getByTargetKey(targetKey)?.imageFileName
                ?.takeIf { it != savedFileName }
                ?.let { oldFiles.add(it) }

            clearLowerOverridesForScope(course, applyScope, preservedFileName = savedFileName, oldFilesOut = oldFiles)

            val config = CourseBlockBackground(
                targetKey = targetKey,
                scope = applyScope,
                mode = CourseBackgroundMode.GIF,
                colorHex = null,
                imageFileName = savedFileName,
                cropParams = cropParams.normalized(),
                imageLuminance = meanLum,
                imageHighVariance = highVar,
                syncToWidget = syncToWidget,
                widgetCropParams = widgetCropParams?.normalized(),
                widgetImageLuminance = widgetLuminance?.coerceIn(0f, 1f),
                widgetImageHighVariance = widgetHighVariance,
                updatedAt = System.currentTimeMillis()
            )
            dao.upsert(config.toEntity())
            cleanupUnreferencedImages(oldFiles)
            notifyScheduleWidgetsImmediately()
        }
    }

    /**
     * Restores the default course color rules for the chosen [applyScope] and refreshes widgets.
     */
    suspend fun resetToDefault(
        course: CourseItem,
        applyScope: CourseBackgroundScope
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val instKey = CourseBackgroundIdentity.instanceKey(course)
            val grpKey = CourseBackgroundIdentity.groupKey(course)
            val subjKey = CourseBackgroundIdentity.subjectKey(course, _subjectCategories.value)
            val oldFiles = mutableSetOf<String>()

            when (applyScope) {
                CourseBackgroundScope.INSTANCE -> {
                    dao.getByTargetKey(instKey)?.imageFileName?.let { oldFiles.add(it) }
                    val groupExists = dao.getByTargetKey(grpKey)
                        ?.let { CourseBackgroundMode.fromWire(it.mode) != CourseBackgroundMode.DEFAULT }
                        ?: false
                    val subjectExists = dao.getByTargetKey(subjKey)
                        ?.let { CourseBackgroundMode.fromWire(it.mode) != CourseBackgroundMode.DEFAULT }
                        ?: false
                    if (groupExists || subjectExists) {
                        dao.upsert(
                            CourseBlockBackground(
                                targetKey = instKey,
                                scope = CourseBackgroundScope.INSTANCE,
                                mode = CourseBackgroundMode.DEFAULT,
                                syncToWidget = false,
                                updatedAt = System.currentTimeMillis()
                            ).toEntity()
                        )
                    } else {
                        dao.deleteByTargetKey(instKey)
                    }
                }
                CourseBackgroundScope.GROUP -> {
                    dao.getByTargetKey(grpKey)?.imageFileName?.let { oldFiles.add(it) }
                    dao.getByTargetKey(instKey)?.imageFileName?.let { oldFiles.add(it) }
                    dao.deleteByTargetKey(instKey)
                    val subjectExists = dao.getByTargetKey(subjKey)
                        ?.let { CourseBackgroundMode.fromWire(it.mode) != CourseBackgroundMode.DEFAULT }
                        ?: false
                    if (subjectExists) {
                        dao.upsert(
                            CourseBlockBackground(
                                targetKey = grpKey,
                                scope = CourseBackgroundScope.GROUP,
                                mode = CourseBackgroundMode.DEFAULT,
                                syncToWidget = false,
                                updatedAt = System.currentTimeMillis()
                            ).toEntity()
                        )
                    } else {
                        dao.deleteByTargetKey(grpKey)
                    }
                }
                CourseBackgroundScope.SUBJECT -> {
                    dao.getByTargetKey(subjKey)?.imageFileName?.let { oldFiles.add(it) }
                    dao.getByTargetKey(grpKey)?.imageFileName?.let { oldFiles.add(it) }
                    dao.getByTargetKey(instKey)?.imageFileName?.let { oldFiles.add(it) }
                    dao.deleteByTargetKey(subjKey)
                    dao.deleteByTargetKey(grpKey)
                    dao.deleteByTargetKey(instKey)
                }
            }

            cleanupUnreferencedImages(oldFiles)
            notifyScheduleWidgetsImmediately()
        }
    }

    private suspend fun cleanupUnreferencedImages(candidates: Set<String>) {
        for (fileName in candidates) {
            if (fileName.isBlank()) continue
            val refs = dao.countImageReferences(fileName)
            if (refs <= 0) {
                CourseBackgroundImageStore.deleteImageFile(appContext, fileName)
            }
        }
    }

    private fun notifyScheduleWidgetsImmediately() {
        runCatching {
            ScheduleWidgetProvider.clearRenderFingerprints()
            if (ScheduleWidgetProvider.getActiveWidgetIds(appContext).isNotEmpty()) {
                ScheduleWidgetRefreshCoordinator.requestRefreshAsync(
                    context = appContext,
                    reason = WidgetRefreshReason.DATA_CHANGED,
                    force = true,
                    target = WidgetRefreshTarget.SCHEDULE_ONLY
                )
            }
        }
    }

    companion object {
        @Volatile
        private var instance: CourseBackgroundRepository? = null

        fun getInstance(context: Context): CourseBackgroundRepository =
            instance ?: synchronized(this) {
                instance ?: CourseBackgroundRepository(context.applicationContext).also { instance = it }
            }
    }
}
