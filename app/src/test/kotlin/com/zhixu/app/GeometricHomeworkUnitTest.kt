package com.zhixu.app

import com.sun.net.httpserver.HttpServer
import com.zhixu.app.data.homework.CalendarExportEventEntity
import com.zhixu.app.data.homework.ChaoxingCourseEntity
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingSource
import com.zhixu.app.data.homework.CollectionAttachmentEntity
import com.zhixu.app.data.homework.CollectionPreviewPageEntity
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.HomeworkAttachmentEntity
import com.zhixu.app.data.homework.HomeworkCollectionEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkQuestionEntity
import com.zhixu.app.data.homework.HomeworkStatusChange
import com.zhixu.app.data.homework.HomeworkSyncEngine
import com.zhixu.app.data.homework.HomeworkSyncResult
import com.zhixu.app.data.homework.HomeworkSyncScope
import com.zhixu.app.data.homework.HomeworkTaskEntity
import com.zhixu.app.data.homework.LocalFileEntity
import com.zhixu.app.data.homework.ScheduleWidgetStateEntity
import com.zhixu.app.data.homework.ScheduledCourseAlarmEntity
import com.zhixu.app.data.homework.StatusHistoryEntity
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TriggeredCourseReminderEntity
import com.zhixu.app.feature.homework.geometric.GEOMETRIC_LEFT_BAR_WIDTH_PX
import com.zhixu.app.feature.homework.geometric.GeometricStatusIconSpec
import com.zhixu.app.feature.homework.geometric.HomeworkAnimationQueue
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyle
import com.zhixu.app.feature.homework.geometric.HomeworkRefreshController
import com.zhixu.app.feature.homework.geometric.HomeworkStatusTransitionMath
import com.zhixu.app.feature.homework.geometric.StatusTransitionStage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class GeometricHomeworkUnitTest {

    @Test
    fun cardStyleAndVisualConstants_matchStrictDesignSpec() {
        assertEquals(HomeworkCardStyle.DEFAULT, HomeworkCardStyle.fromWire(null))
        assertEquals(HomeworkCardStyle.DEFAULT, HomeworkCardStyle.fromWire("unknown"))
        assertEquals(HomeworkCardStyle.GEOMETRIC, HomeworkCardStyle.fromWire("geometric"))
        assertEquals(HomeworkCardStyle.GEOMETRIC, HomeworkCardStyle.fromWire("GEOMETRIC"))

        // Mandatory 15px yellow vertical left bar & 40% background icon opacity
        assertEquals(15f, GEOMETRIC_LEFT_BAR_WIDTH_PX, 0.0001f)
        assertEquals(0.40f, GeometricStatusIconSpec.BACKGROUND_ICON_ALPHA, 0.0001f)

        // All 4 Material Symbols Sharp SVG vector paths must parse cleanly and be non-empty
        for (status in TaskStatus.entries) {
            val raw = GeometricStatusIconSpec.vectorPathDataFor(status)
            assertTrue("Raw SVG path must be non-blank for $status", raw.isNotBlank())
            val nodes = GeometricStatusIconSpec.parseVectorPathNodes(status)
            assertTrue("Parsed PathNodes must be non-empty for $status", nodes.size >= 4)
        }

        // Oversized background icon must extend past right and bottom edges for partial occlusion
        val cardW = 900f
        val cardH = 220f
        val (origin, side) = GeometricStatusIconSpec.computeCroppedBackdropBounds(cardW, cardH)
        assertTrue("Icon should be oversized relative to card height", side > cardH)
        assertTrue("Right portion must clip beyond card right edge", origin.x + side > cardW)
        assertTrue("Bottom portion must clip beyond card bottom edge", origin.y + side > cardH)
        assertTrue("Left portion must remain visible inside right half", origin.x < cardW && origin.x > cardW * 0.45f)
    }

    @Test
    fun statusTransitionMath_followsRefinedTimelineInvertedColorsAndFour35msInFlightBlinks() {
        // Theme-inverted cover & checkmark colors: dark -> white cover + dark check; light -> black cover + white check
        assertEquals(HomeworkStatusTransitionMath.DarkModeCoverColor, HomeworkStatusTransitionMath.coverColorFor(isDarkTheme = true))
        assertEquals(HomeworkStatusTransitionMath.LightModeCoverColor, HomeworkStatusTransitionMath.coverColorFor(isDarkTheme = false))
        assertEquals(HomeworkStatusTransitionMath.DarkModeCheckmarkColor, HomeworkStatusTransitionMath.checkmarkColorFor(isDarkTheme = true))
        assertEquals(HomeworkStatusTransitionMath.LightModeCheckmarkColor, HomeworkStatusTransitionMath.checkmarkColorFor(isDarkTheme = false))
        assertNotEquals(
            HomeworkStatusTransitionMath.coverColorFor(isDarkTheme = true),
            HomeworkStatusTransitionMath.coverColorFor(isDarkTheme = false)
        )

        // Total duration strictly 1300ms (340 + 560 + 400)
        assertEquals(340, HomeworkStatusTransitionMath.STAGE_A_END_MS)
        assertEquals(900, HomeworkStatusTransitionMath.STAGE_BC_END_MS)
        assertEquals(1300, HomeworkStatusTransitionMath.TOTAL_DURATION_MS)

        // Stage A: 0..340ms nonlinear left-to-right cover
        val aStart = HomeworkStatusTransitionMath.evaluateAtMillis(0f)
        val aMid = HomeworkStatusTransitionMath.evaluateAtMillis(HomeworkStatusTransitionMath.STAGE_A_COVER_MS * 0.5f)
        assertEquals(StatusTransitionStage.WHITE_COVER, aStart.stage)
        assertEquals(0f, aStart.whiteCoverFraction, 0.001f)
        assertEquals(0f, aStart.checkmarkDrawProgress, 0.001f)
        assertEquals(1f, aStart.overlayAlpha, 0.001f)
        assertFalse(aStart.revealUpdatedCard)

        assertEquals(StatusTransitionStage.WHITE_COVER, aMid.stage)
        assertTrue("Stage A must use nonlinear curve (faster than 0.5 at midpoint)", aMid.whiteCoverFraction > 0.65f)
        assertEquals(0f, aMid.checkmarkDrawProgress, 0.001f)
        assertFalse(aMid.revealUpdatedCard)

        // Stage B+C: 340..900ms — ✔ draws across 480ms with EXACTLY 4 × 35ms in-flight blinks (140..420ms)
        // BEFORE drawing finishes, while cover overlay stays strictly 100% solid (overlayAlpha == 1f)
        val preBlink = HomeworkStatusTransitionMath.evaluateAtMillis(HomeworkStatusTransitionMath.STAGE_A_END_MS + 80f)
        assertEquals(StatusTransitionStage.CHECKMARK_DRAW, preBlink.stage)
        assertEquals(1f, preBlink.whiteCoverFraction, 0.001f)
        assertEquals(1f, preBlink.overlayAlpha, 0.001f)
        assertEquals(1f, preBlink.checkmarkAlpha, 0.001f)
        assertTrue(preBlink.checkmarkDrawProgress > 0f && preBlink.checkmarkDrawProgress < 1f)
        assertFalse(preBlink.revealUpdatedCard)

        var dimTransitions = 0
        var prevWasDim = false
        for (offsetMs in 0 until HomeworkStatusTransitionMath.STAGE_BC_TOTAL_MS step 5) {
            val f = HomeworkStatusTransitionMath.evaluateAtMillis((HomeworkStatusTransitionMath.STAGE_A_END_MS + offsetMs).toFloat())
            assertEquals("Cover must remain 100% solid throughout Stage B+C", 1f, f.overlayAlpha, 0.0001f)
            assertEquals(1f, f.whiteCoverFraction, 0.0001f)
            assertFalse("Underlying card must stay hidden before Stage D", f.revealUpdatedCard)
            val isDim = f.checkmarkAlpha < 0.5f
            if (isDim) {
                assertTrue(
                    "Blink must occur strictly before stroke drawing completes (offset=$offsetMs, draw=${f.checkmarkDrawProgress})",
                    offsetMs in HomeworkStatusTransitionMath.BLINK_START_OFFSET_MS until HomeworkStatusTransitionMath.BLINK_END_OFFSET_MS &&
                        f.checkmarkDrawProgress < 1f
                )
            }
            if (isDim && !prevWasDim) dimTransitions++
            prevWasDim = isDim
        }
        assertEquals("Must produce exactly 4 crisp 35ms ✔-only blinks during draw", 4, dimTransitions)

        // Post-blink settle beat (e.g. 850ms): 100% drawn & solid before Stage D
        val settle = HomeworkStatusTransitionMath.evaluateAtMillis(860f)
        assertEquals(StatusTransitionStage.CHECKMARK_DRAW, settle.stage)
        assertEquals(1f, settle.checkmarkDrawProgress, 0.001f)
        assertEquals(1f, settle.checkmarkAlpha, 0.001f)
        assertEquals(1f, settle.overlayAlpha, 0.001f)
        assertFalse(settle.revealUpdatedCard)

        // Stage D: 900..1300ms — 20px quantized Gaussian blur fade-out revealing updated card
        val dEarly = HomeworkStatusTransitionMath.evaluateAtMillis(HomeworkStatusTransitionMath.STAGE_BC_END_MS + 40f)
        val dLate = HomeworkStatusTransitionMath.evaluateAtMillis(HomeworkStatusTransitionMath.TOTAL_DURATION_MS - 30f)
        assertEquals(StatusTransitionStage.BLUR_FADE_OUT, dEarly.stage)
        assertEquals(StatusTransitionStage.BLUR_FADE_OUT, dLate.stage)
        assertTrue(dEarly.revealUpdatedCard)
        assertTrue(dLate.revealUpdatedCard)
        assertTrue("Blur must increase during Stage D", dLate.quantizedBlurPx >= dEarly.quantizedBlurPx)
        assertTrue("Blur must stay within 0..20px 2px quantized pool", dLate.quantizedBlurPx in 0..20 && dLate.quantizedBlurPx % 2 == 0)
        assertTrue("Overlay must fade out during Stage D", dLate.overlayAlpha < dEarly.overlayAlpha)

        // Completed at 1300ms
        val done = HomeworkStatusTransitionMath.evaluateAtMillis(HomeworkStatusTransitionMath.TOTAL_DURATION_MS.toFloat())
        assertEquals(StatusTransitionStage.COMPLETED, done.stage)
        assertEquals(0f, done.overlayAlpha, 0.001f)
        assertEquals(0, done.quantizedBlurPx)
        assertTrue(done.revealUpdatedCard)
    }

    @Test
    fun animationQueue_enforcesTopToBottomOrderStrict100msStaggerAndCleanLifecycle() {
        val queue = HomeworkAnimationQueue()
        val ordered = listOf("task_top", "task_mid", "task_bot")

        // Unchanged status transitions must be ignored
        val noOp = queue.enqueueStatusChanges(
            changes = listOf(HomeworkStatusChange("task_top", TaskStatus.TODO, TaskStatus.TODO)),
            orderedListKeys = ordered
        )
        assertTrue(noOp.isEmpty())
        assertTrue(queue.activeTransitions.value.isEmpty())

        // Out-of-order status diffs must be scheduled strictly top-to-bottom at 0ms, 100ms, 200ms
        val scheduled = queue.enqueueStatusChanges(
            changes = listOf(
                HomeworkStatusChange("task_bot", TaskStatus.TODO, TaskStatus.GRADED),
                HomeworkStatusChange("task_top", TaskStatus.TODO, TaskStatus.SUBMITTED),
                HomeworkStatusChange("task_mid", TaskStatus.TODO, TaskStatus.GRADED)
            ),
            orderedListKeys = ordered
        )
        assertEquals(listOf("task_top", "task_mid", "task_bot"), scheduled.map { it.taskKey })
        assertEquals(listOf(0L, 100L, 200L), scheduled.map { it.startDelayMs })
        assertEquals(setOf("task_top", "task_mid", "task_bot"), queue.pinnedTaskKeys.value)

        // Stale eventId completion must NOT drop a newer coalesced event
        val firstTopEvent = scheduled[0].eventId
        val superseded = queue.enqueueStatusChanges(
            changes = listOf(HomeworkStatusChange("task_top", TaskStatus.SUBMITTED, TaskStatus.GRADED)),
            orderedListKeys = ordered
        )
        assertNotEquals(firstTopEvent, superseded[0].eventId)
        queue.markCompleted("task_top", firstTopEvent)
        assertTrue("Stale completion ignored", "task_top" in queue.activeTransitions.value)

        queue.markCompleted("task_top", superseded[0].eventId)
        assertFalse("task_top" in queue.activeTransitions.value)
        assertFalse("task_top" in queue.pinnedTaskKeys.value)

        // cancelAll clears everything immediately
        queue.cancelAll()
        assertTrue(queue.activeTransitions.value.isEmpty())
        assertTrue(queue.pinnedTaskKeys.value.isEmpty())
    }

    @Test
    fun refreshController_coalescesConcurrentRequestsAndResetsLoadingOnError() = runBlocking {
        val queue = HomeworkAnimationQueue()
        val controller = HomeworkRefreshController(this, queue)
        val execCount = AtomicInteger(0)

        // Launch two concurrent refreshes -> only ONE network execution should run
        val jobs = listOf(
            async {
                controller.refresh(
                    syncScope = HomeworkSyncScope.WORKS_ONLY,
                    fromPullToRefresh = true,
                    orderedVisibleKeysProvider = { listOf("w1", "w2") },
                    executeSync = {
                        execCount.incrementAndGet()
                        delay(80L)
                        HomeworkSyncResult(
                            courseCount = 1,
                            taskCount = 2,
                            statusChanges = listOf(HomeworkStatusChange("w2", TaskStatus.TODO, TaskStatus.GRADED)),
                            hasDataChanged = true
                        )
                    }
                )
            },
            async {
                delay(15L)
                controller.refresh(
                    syncScope = HomeworkSyncScope.WORKS_ONLY,
                    fromPullToRefresh = true,
                    orderedVisibleKeysProvider = { listOf("w1", "w2") },
                    executeSync = {
                        execCount.incrementAndGet()
                        HomeworkSyncResult(courseCount = 1, taskCount = 2)
                    }
                )
            }
        )
        val results = jobs.awaitAll()
        assertEquals(1, execCount.get())
        assertEquals(2, results.size)
        assertFalse(controller.state.value.isPullRefreshing)
        assertFalse(controller.state.value.isRefreshing)
        assertEquals(setOf("w2"), queue.activeTransitions.value.keys)

        // Failure path must still reset refreshing state cleanly
        var threw = false
        try {
            controller.refresh(
                syncScope = HomeworkSyncScope.WORKS_ONLY,
                fromPullToRefresh = true,
                orderedVisibleKeysProvider = { emptyList() },
                executeSync = { throw IllegalStateException("network boom") }
            )
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertFalse(controller.state.value.isPullRefreshing)
        assertFalse(controller.state.value.isRefreshing)
    }

    @Test
    fun syncEngine_fetchesConcurrentlyDetectsStatusChangesAndSkipsUnchangedWrites() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newFixedThreadPool(8)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val courseCount = 6
        val markCourse1Done = AtomicBoolean(false)

        server.createContext("/mycourse/backclazzdata") { ex ->
            val channels = (1..courseCount).joinToString(",") { i ->
                """
                {
                  "content": {
                    "id": "cls$i",
                    "course": { "data": [{ "id": "c$i", "name": "并发课程$i", "teacherfactor": "王老师" }] }
                  }
                }
                """.trimIndent()
            }
            val json = """{"result":1,"channelList":[$channels]}""".toByteArray()
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        server.createContext("/phone/moocAnalysis/workList") { ex ->
            val q = ex.requestURI.query.orEmpty()
            val cid = q.substringAfter("courseId=").substringBefore("&")
            Thread.sleep(110L)
            val statusAttr = if (cid == "c1" && markCourse1Done.get()) """status="4" score="98"""" else """status="1""""
            val statusLabel = if (cid == "c1" && markCourse1Done.get()) "已完成" else "未完成"
            val numId = cid.removePrefix("c")
            val html = """
                <dl>
                  <dt data="/work/phone/task-work?workId=${numId}01" $statusAttr>
                    <h3>作业 $cid</h3>
                    <span>截止时间：2026-12-30 23:59</span>
                    <b>$statusLabel</b>
                  </dt>
                </dl>
            """.trimIndent().toByteArray()
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.start()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=1" })
            val source = ChaoxingSource(http, apiBaseUrl = baseUrl)
            val dao = CountingInMemoryHomeworkDao()
            val engine = HomeworkSyncEngine(source, dao, courseDelayMs = 0L, detailDelayMs = 0L, maxConcurrency = 6)

            // 1. First sync runs concurrently (6 * 110ms = 660ms serial -> concurrent finishes well under 520ms)
            val first = engine.sync(scope = HomeworkSyncScope.WORKS_ONLY)
            assertFalse(first.authExpired)
            assertEquals(courseCount, first.workCount)
            assertTrue("First sync should record data change", first.hasDataChanged)
            assertTrue("First sync must not fabricate status changes on brand-new tasks", first.statusChanges.isEmpty())
            assertTrue(
                "Concurrent fetch should be faster than serial (elapsed=${first.elapsedMs}ms)",
                first.elapsedMs < 550L
            )
            val writesAfterFirst = dao.taskUpsertCalls.get()

            // 2. Second identical sync -> ZERO DB task writes & ZERO status changes
            val second = engine.sync(scope = HomeworkSyncScope.WORKS_ONLY)
            assertFalse("Unchanged sync must report hasDataChanged=false", second.hasDataChanged)
            assertTrue("Unchanged sync must produce empty statusChanges", second.statusChanges.isEmpty())
            assertEquals("Unchanged sync must skip redundant task upserts", writesAfterFirst, dao.taskUpsertCalls.get())

            // 3. Third sync with c1 completing -> detects exact TODO -> GRADED status change
            markCourse1Done.set(true)
            val third = engine.sync(scope = HomeworkSyncScope.WORKS_ONLY)
            assertTrue(third.hasDataChanged)
            assertEquals(1, third.statusChanges.size)
            assertEquals("WORK|c1|#101", third.statusChanges[0].taskKey)
            assertEquals(TaskStatus.TODO, third.statusChanges[0].fromStatus)
            assertEquals(TaskStatus.GRADED, third.statusChanges[0].toStatus)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private class CountingInMemoryHomeworkDao : HomeworkDao {
        private val courses = LinkedHashMap<String, ChaoxingCourseEntity>()
        private val tasks = LinkedHashMap<String, HomeworkTaskEntity>()
        private val history = mutableListOf<StatusHistoryEntity>()
        val taskUpsertCalls = AtomicInteger(0)

        override fun observeCourses(): Flow<List<ChaoxingCourseEntity>> = MutableStateFlow(courses.values.toList())
        override suspend fun allCourses(): List<ChaoxingCourseEntity> = courses.values.toList()
        override suspend fun upsertCourses(list: List<ChaoxingCourseEntity>) {
            list.forEach { courses[it.id] = it }
        }
        override fun observeTasks(): Flow<List<HomeworkTaskEntity>> = MutableStateFlow(tasks.values.toList())
        override suspend fun allTasks(): List<HomeworkTaskEntity> = tasks.values.toList()
        override suspend fun getTask(key: String): HomeworkTaskEntity? = tasks[key]
        override suspend fun upsertTasks(list: List<HomeworkTaskEntity>) {
            taskUpsertCalls.incrementAndGet()
            list.forEach { tasks[it.key] = it }
        }
        override suspend fun deletePreviewDemoTasks() {
            tasks.entries.removeIf { it.value.isPreviewDemo != 0 }
        }
        override suspend fun pruneOrphanQuestions() = Unit
        override suspend fun pruneOrphanAttachments() = Unit
        override suspend fun deleteStaleTasksInCourse(courseId: String, keepKeys: List<String>) {
            val keep = keepKeys.toSet()
            tasks.entries.removeIf { it.value.courseId == courseId && it.value.type == "work" && it.key !in keep }
        }
        override suspend fun deleteAllTasksInCourse(courseId: String) {
            tasks.entries.removeIf { it.value.courseId == courseId && it.value.type == "work" }
        }
        override suspend fun addHistory(entry: StatusHistoryEntity) {
            history.add(entry)
        }
        override suspend fun historyForTask(taskKey: String): List<StatusHistoryEntity> =
            history.filter { it.taskKey == taskKey }
        override fun observeAllQuestions(): Flow<List<HomeworkQuestionEntity>> = MutableStateFlow(emptyList())
        override suspend fun getQuestionsForTask(taskKey: String): List<HomeworkQuestionEntity> = emptyList()
        override suspend fun deleteQuestionsForTask(taskKey: String) = Unit
        override suspend fun upsertQuestions(list: List<HomeworkQuestionEntity>) = Unit
        override fun observeAllAttachments(): Flow<List<HomeworkAttachmentEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAttachmentsForTask(taskKey: String): List<HomeworkAttachmentEntity> = emptyList()
        override suspend fun upsertAttachments(list: List<HomeworkAttachmentEntity>) = Unit
        override suspend fun clearAllTasks() = tasks.clear()
        override suspend fun clearAllCourses() = courses.clear()
        override suspend fun clearAllQuestions() = Unit
        override suspend fun clearAllAttachments() = Unit
        override fun observeLocalFiles(): Flow<List<LocalFileEntity>> = MutableStateFlow(emptyList())
        override suspend fun allLocalFiles(): List<LocalFileEntity> = emptyList()
        override suspend fun getLocalFile(localFileId: String): LocalFileEntity? = null
        override suspend fun findLocalFileByObjectId(objectId: String): LocalFileEntity? = null
        override suspend fun findLocalFilesByObjectId(objectId: String): List<LocalFileEntity> = emptyList()
        override suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity? = null
        override suspend fun findLocalFilesByAttachmentId(attachmentId: String): List<LocalFileEntity> = emptyList()
        override suspend fun findLocalFileByContentUri(contentUri: String): LocalFileEntity? = null
        override suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity? = null
        override suspend fun upsertLocalFile(entity: LocalFileEntity) = Unit
        override suspend fun upsertLocalFiles(entities: List<LocalFileEntity>) = Unit
        override suspend fun updateLocalFileAssociations(
            localFileId: String,
            courseId: String,
            courseName: String,
            linkedCourseKey: String,
            subjectCode: String,
            taskKey: String,
            taskTitle: String
        ) = Unit
        override suspend fun updateLocalFileCourseAssociation(
            localFileId: String,
            courseId: String,
            courseName: String,
            linkedCourseKey: String
        ) = Unit
        override suspend fun updateTaskWorkParams(
            key: String,
            cpi: String,
            workId: String,
            workAnswerId: String,
            oldWorkId: String,
            workEnc: String,
            answerUrl: String,
            updatedAt: Long
        ) = Unit
        override suspend fun deleteLocalFileById(localFileId: String) = Unit
        override suspend fun deleteLocalFilesByIds(localFileIds: List<String>) = Unit
        override fun observeHomeworkCollections(): Flow<List<HomeworkCollectionEntity>> = MutableStateFlow(emptyList())
        override suspend fun allHomeworkCollections(): List<HomeworkCollectionEntity> = emptyList()
        override suspend fun getHomeworkCollectionByTaskKey(taskKey: String): HomeworkCollectionEntity? = null
        override suspend fun getHomeworkCollectionById(collectionId: String): HomeworkCollectionEntity? = null
        override suspend fun upsertHomeworkCollection(collection: HomeworkCollectionEntity) = Unit
        override suspend fun deleteHomeworkCollectionById(collectionId: String) = Unit
        override fun observeAllCollectionAttachments(): Flow<List<CollectionAttachmentEntity>> = MutableStateFlow(emptyList())
        override suspend fun getCollectionAttachments(collectionId: String): List<CollectionAttachmentEntity> = emptyList()
        override suspend fun getCollectionAttachmentById(collectionAttachmentId: String): CollectionAttachmentEntity? = null
        override suspend fun findCollectionAttachmentByObjectId(collectionId: String, objectId: String): CollectionAttachmentEntity? = null
        override suspend fun findCollectionAttachmentByAttachmentId(collectionId: String, attachmentId: String): CollectionAttachmentEntity? = null
        override suspend fun upsertCollectionAttachment(attachment: CollectionAttachmentEntity) = Unit
        override suspend fun deleteCollectionAttachmentById(collectionAttachmentId: String) = Unit
        override suspend fun deleteCollectionAttachmentsForCollection(collectionId: String) = Unit
        override fun observeAllCollectionPreviewPages(): Flow<List<CollectionPreviewPageEntity>> = MutableStateFlow(emptyList())
        override suspend fun getPagesForCollectionAttachment(collectionAttachmentId: String): List<CollectionPreviewPageEntity> = emptyList()
        override suspend fun getPagesForCollection(collectionId: String): List<CollectionPreviewPageEntity> = emptyList()
        override suspend fun upsertCollectionPreviewPages(pages: List<CollectionPreviewPageEntity>) = Unit
        override suspend fun deleteCollectionPreviewPageById(pageId: String) = Unit
        override suspend fun deleteCollectionPreviewPagesForAttachment(collectionAttachmentId: String) = Unit
        override suspend fun deleteCollectionPreviewPagesForCollection(collectionId: String) = Unit
        override fun observeReminderConfig(): Flow<CourseReminderConfigEntity?> = MutableStateFlow(null)
        override suspend fun getReminderConfig(): CourseReminderConfigEntity? = null
        override suspend fun upsertReminderConfig(config: CourseReminderConfigEntity) = Unit
        override suspend fun hasTriggeredReminder(instanceKey: String): Boolean = false
        override suspend fun markReminderTriggered(entry: TriggeredCourseReminderEntity) = Unit
        override suspend fun pruneOldTriggeredReminders(olderThanMillis: Long) = Unit
        override suspend fun allScheduledAlarms(): List<ScheduledCourseAlarmEntity> = emptyList()
        override suspend fun upsertScheduledAlarms(alarms: List<ScheduledCourseAlarmEntity>) = Unit
        override suspend fun clearAllScheduledAlarms() = Unit
        override suspend fun getWidgetState(appWidgetId: Int): ScheduleWidgetStateEntity? = null
        override suspend fun upsertWidgetState(state: ScheduleWidgetStateEntity) = Unit
        override suspend fun deleteWidgetState(appWidgetId: Int) = Unit
        override fun observeCalendarExportEvents(): Flow<List<CalendarExportEventEntity>> = MutableStateFlow(emptyList())
        override suspend fun allCalendarExportEvents(): List<CalendarExportEventEntity> = emptyList()
        override suspend fun getCalendarExportEvent(instanceKey: String): CalendarExportEventEntity? = null
        override suspend fun upsertCalendarExportEvent(event: CalendarExportEventEntity) = Unit
        override suspend fun upsertCalendarExportEvents(events: List<CalendarExportEventEntity>) = Unit
        override suspend fun deleteCalendarExportEvent(instanceKey: String) = Unit
        override suspend fun clearAllCalendarExportEvents() = Unit
    }
}
