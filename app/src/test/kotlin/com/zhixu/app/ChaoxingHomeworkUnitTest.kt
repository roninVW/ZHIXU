package com.zhixu.app

import com.zhixu.app.data.homework.AttachmentDownloadOutcome
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.AttachmentResolveResult
import com.zhixu.app.data.homework.CalendarExportEventEntity
import com.zhixu.app.data.homework.ChaoxingAttachmentResolver
import com.zhixu.app.data.homework.ChaoxingCookieVault
import com.zhixu.app.data.homework.ChaoxingCourse
import com.zhixu.app.data.homework.ChaoxingCourseEntity
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingParsers
import com.zhixu.app.data.homework.ChaoxingPreviewImageSaver
import com.zhixu.app.data.homework.ChaoxingSource
import com.zhixu.app.data.homework.CollectionAttachmentEntity
import com.zhixu.app.data.homework.CollectionPreviewPageEntity
import com.zhixu.app.data.homework.CourseReminderConfigEntity
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkAttachmentDownloader
import com.zhixu.app.data.homework.HomeworkAttachmentEntity
import com.zhixu.app.data.homework.HomeworkCollectionEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkQuestionEntity
import com.zhixu.app.data.homework.HomeworkSyncEngine
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskEntity
import com.zhixu.app.data.homework.LocalFileEntity
import com.zhixu.app.data.homework.LocalFileOrigin
import com.zhixu.app.data.homework.PreviewImageSaveOutcome
import com.zhixu.app.data.homework.QuestionType
import com.zhixu.app.data.homework.ResolveOpenUrlOutcome
import com.zhixu.app.data.homework.ScheduleWidgetStateEntity
import com.zhixu.app.data.homework.ScheduledCourseAlarmEntity
import com.zhixu.app.data.homework.StatusHistoryEntity
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.TriggeredCourseReminderEntity
import com.zhixu.app.data.homework.ValidatedImagePayload
import com.zhixu.app.data.homework.normalizeCourseLinkKey
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.homework.toEntity
import com.zhixu.app.feature.homework.ChaoxingWebActivity
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.concurrent.atomic.AtomicInteger

class ChaoxingHomeworkUnitTest {

    private val sampleCourse = ChaoxingCourse(
        id = "234567",
        name = "操作系统原理",
        clazzId = "88888",
        teacher = "陈老师",
        subject = Subject.CS
    )

    @Test
    fun parseTime_handlesAllFourChaoxingFormatsAndYearRollover() {
        val refNow = GregorianCalendar(2026, Calendar.DECEMBER, 4, 12, 0, 0).timeInMillis

        val t1 = ChaoxingParsers.parseTime("2026-12-18 23:59", refNow)
        assertNotNull(t1)
        val c1 = Calendar.getInstance().apply { timeInMillis = t1!! }
        assertEquals(2026, c1.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, c1.get(Calendar.MONTH))
        assertEquals(18, c1.get(Calendar.DAY_OF_MONTH))
        assertEquals(23, c1.get(Calendar.HOUR_OF_DAY))
        assertEquals(59, c1.get(Calendar.MINUTE))

        val t2 = ChaoxingParsers.parseTime("截止：2026/12/20", refNow)
        assertNotNull(t2)
        val c2 = Calendar.getInstance().apply { timeInMillis = t2!! }
        assertEquals(20, c2.get(Calendar.DAY_OF_MONTH))
        assertEquals(23, c2.get(Calendar.HOUR_OF_DAY))

        val t3 = ChaoxingParsers.parseTime("2026年12月25日 18:30", refNow)
        assertNotNull(t3)
        val c3 = Calendar.getInstance().apply { timeInMillis = t3!! }
        assertEquals(18, c3.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, c3.get(Calendar.MINUTE))

        // Short date > 30 days in past (e.g., 01-15 when refNow is Dec 4, 2026) rolls to 2027
        val t4 = ChaoxingParsers.parseTime("01-15 20:00", refNow)
        assertNotNull(t4)
        val c4 = Calendar.getInstance().apply { timeInMillis = t4!! }
        assertEquals(2027, c4.get(Calendar.YEAR))
        assertEquals(Calendar.JANUARY, c4.get(Calendar.MONTH))
        assertEquals(15, c4.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun workList_parsesStatusDueScoreAndStableKeys() {
        val workHtml = """
            <dl>
              <dt data="/work/phone/task-work?workId=901&courseId=234567" status="1">
                <h3>实验一：进程创建</h3>
                <p>2026-12-01 08:00</p>
                <span>截止时间：2026-12-10 23:59</span>
                <b>未完成</b>
              </dt>
              <dt data="/work/phone/task-work?workId=902&courseId=234567" status="4" score="96.5">
                <h3>习题二：内存管理</h3>
                <b>已完成</b>
              </dt>
              <dt data="/work/phone/task-work?workId=903&courseId=234567" status="3">
                <h3>习题三：文件系统</h3>
                <span>本次成绩：88</span>
                <b>待批阅</b>
              </dt>
            </dl>
        """.trimIndent()

        val works = ChaoxingParsers.workList(workHtml, sampleCourse)
        assertEquals(3, works.size)
        assertEquals("WORK|234567|#901", works[0].key)
        assertEquals(TaskStatus.TODO, works[0].status)
        assertNotNull(works[0].dueAt)
        assertEquals("96.5", works[1].score)
        assertEquals(TaskStatus.GRADED, works[1].status)
        assertEquals("88", works[2].score)
        assertEquals(TaskStatus.SUBMITTED, works[2].status)
    }

    @Test
    fun scoreAndAnswerUrlExtraction_coverAllPatternsAndIgnoreZeroScore() {
        assertNull(ChaoxingParsers.scoreFromJson("""{"score": 0, "status": "pending"}"""))
        assertEquals("87.5", ChaoxingParsers.scoreFromJson("""{"myScore": "87.5"}"""))

        val cpHtml = """
            <script>
              var _CP_ = '/mooc-ans';
              var url = location.origin + _CP_ + '/work/doHomeWorkNew?workId=123&amp;clazzId=456';
            </script>
        """.trimIndent()
        val extracted = ChaoxingParsers.extractAnswerUrl(cpHtml)
        assertEquals("https://mooc1-api.chaoxing.com/mooc-ans/work/doHomeWorkNew?workId=123&clazzId=456", extracted)
        assertTrue(ChaoxingParsers.isAnswerUrl(extracted!!))
        assertEquals(
            "https://mooc1.chaoxing.com/mooc-ans/work/doHomeWorkNew?workId=123&clazzId=456",
            ChaoxingParsers.toWebHost(extracted)
        )
        assertEquals(
            extracted,
            ChaoxingParsers.toApiHost(ChaoxingParsers.toWebHost(extracted))
        )

        val k1 = ChaoxingParsers.keyOf(TaskType.WORK, "c1", "周测", "", publishAt = 1000L)
        val k2 = ChaoxingParsers.keyOf(TaskType.WORK, "c1", "周测", "", publishAt = 2000L)
        assertNotEquals(k1, k2)
    }

    @Test
    fun subjectClassifierAndTaskBuckets_secondaryExpirationCheck() {
        assertEquals(Subject.MATH, SubjectClassifier.classify("高等数学 A"))
        assertEquals(Subject.CS, SubjectClassifier.classify("操作系统原理"))
        assertEquals(Subject.EE, SubjectClassifier.classify("数字信号处理与FPGA"))
        assertEquals(Subject.ENGLISH, SubjectClassifier.classify("大学学术英语"))
        assertEquals(Subject.POLITICS, SubjectClassifier.classify("马克思主义基本原理"))
        assertEquals(Subject.OTHER, SubjectClassifier.classify("神秘未知课程"))

        val now = 1_700_000_000_000L
        val overdueTodo = HomeworkTask(
            key = "k1",
            courseId = "c1",
            courseName = "高数",
            clazzId = "cl1",
            subject = Subject.MATH,
            type = TaskType.WORK,
            title = "逾期作业",
            status = TaskStatus.TODO,
            statusText = "未完成",
            dueAt = now - 60_000L
        )
        assertEquals(TaskStatus.EXPIRED, TaskBuckets.effectiveStatus(overdueTodo, now))

        val activeTodo = overdueTodo.copy(dueAt = now + 60_000L)
        assertEquals(TaskStatus.TODO, TaskBuckets.effectiveStatus(activeTodo, now))
    }

    @Test
    fun detailParser_filtersPageChromeLogosAndKeepsFormulaAndImageOptionsAligned() {
        val html = """
            <html>
            <body>
              <header class="topbar">
                <img src="/static/img/chaoxing_logo.png" alt="学习通Logo" class="logo" />
                <img src="/images/icon_back.svg" alt="返回" class="btn-icon" />
                <div class="avatar"><img src="/photo/head_user.jpg" alt="用户头像" /></div>
              </header>

              <div class="questionLi" typename="单选题">
                <div class="toolbar"><img src="/images/common/share.png" alt="分享" /></div>
                <h3 class="mark_name">
                  1. <span class="colorShallow">(单选题, 10分)</span>
                  根据下列电路图与公式，选出正确波形：
                  <img src="/uploads/formula_small.png" width="28" height="16" />
                  <img src="/uploads/circuit_diagram.svg" />
                  <img src="/uploads/circuit_diagram.svg" />
                  <img src="/static/loading.gif" alt="加载中" />
                  <img src="https://hm.baidu.com/track/1x1.gif" width="1" height="1" />
                </h3>
                <div class="stem_answer">
                  <div class="answerBg">
                    <span class="num_option">A</span>
                    <div class="answer_p">
                      <p><img src="/uploads/opt_a_wave.png" /></p>
                    </div>
                  </div>
                  <div class="answerBg">
                    <span class="num_option">B</span>
                    <div class="answer_p">
                      <div><span>正弦叠加波形：</span><img src="/uploads/opt_b_1.png" /><img src="/uploads/opt_b_2.png" /></div>
                    </div>
                  </div>
                  <div class="answerBg">
                    <span class="num_option">C</span>
                    <div class="answer_p">
                      <img src="/uploads/opt_c_wave.png" />
                    </div>
                  </div>
                </div>
              </div>
            </body>
            </html>
        """.trimIndent()

        val parsed = ChaoxingDetailParser.parse(
            taskKey = "WORK|234567|#900",
            html = html,
            baseUrl = "https://mooc1-api.chaoxing.com/mooc-ans/work/doHomeWorkNew?workId=900"
        )

        assertEquals(1, parsed.questions.size)
        val q = parsed.questions[0]

        // 1. Stem images keep genuine small formula PNG & SVG diagram (deduplicated), ZERO logos/icons/avatars/loading/1x1
        // AND ZERO option images leaked into stem!
        assertEquals(
            listOf(
                "https://mooc1-api.chaoxing.com/uploads/formula_small.png",
                "https://mooc1-api.chaoxing.com/uploads/circuit_diagram.svg"
            ),
            q.imageUrls
        )
        assertFalse(q.stem.contains("<img"))

        // 2. Options strictly aligned with A, B, C (pure image-only A & C + mixed multi-image B!)
        assertEquals(3, q.options.size)
        assertEquals("A", q.options[0].label)
        assertEquals("", q.options[0].content)
        assertEquals(listOf("https://mooc1-api.chaoxing.com/uploads/opt_a_wave.png"), q.options[0].imageUrls)

        assertEquals("B", q.options[1].label)
        assertTrue(q.options[1].content.contains("正弦叠加波形"))
        assertEquals(
            listOf(
                "https://mooc1-api.chaoxing.com/uploads/opt_b_1.png",
                "https://mooc1-api.chaoxing.com/uploads/opt_b_2.png"
            ),
            q.options[1].imageUrls
        )

        assertEquals("C", q.options[2].label)
        assertEquals("", q.options[2].content)
        assertEquals(listOf("https://mooc1-api.chaoxing.com/uploads/opt_c_wave.png"), q.options[2].imageUrls)

        // 3. Room entity serialization round-trip preserves option images cleanly
        val roundTrip = q.toEntity().toDomain()
        assertEquals(q.options, roundTrip.options)
        assertEquals(q.imageUrls, roundTrip.imageUrls)

        // 4. Question images must NOT leak into attachments!
        assertTrue(parsed.attachments.isEmpty())
    }

    @Test
    fun syncEngine_fetchesWorksAndExamsIndependentlyDeduplicatesAndPreservesHistory() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val workHits = AtomicInteger(0)
        val examHits = AtomicInteger(0)
        var failWorks = false
        var failExams = false
        var examScoreV2 = false

        server.createContext("/mycourse/backclazzdata") { ex ->
            val json = """
                {
                  "result": 1,
                  "channelList": [
                    {
                      "content": {
                        "id": "cls1",
                        "course": { "data": [{ "id": "c1", "name": "操作系统原理", "teacherfactor": "陈老师" }] }
                      }
                    }
                  ]
                }
            """.trimIndent().toByteArray()
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        server.createContext("/phone/moocAnalysis/workList") { ex ->
            workHits.incrementAndGet()
            if (failWorks) {
                ex.sendResponseHeaders(500, 0)
                ex.responseBody.close()
                return@createContext
            }
            val html = """
                <dl>
                  <dt data="/work/phone/task-work?workId=101" status="1"><h3>OS实验一</h3><b>未完成</b></dt>
                  <dt data="/work/phone/task-work?workId=102"><h3>OS实验二</h3><b>已提交</b></dt>
                  <dt data="/work/phone/task-work?workId=103" status="4" score="95"><h3>OS实验三</h3><b>已完成</b></dt>
                </dl>
            """.trimIndent().toByteArray()
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/phone/moocAnalysis/examList") { ex ->
            examHits.incrementAndGet()
            if (failExams) {
                ex.sendResponseHeaders(503, 0)
                ex.responseBody.close()
                return@createContext
            }
            val html = if (!examScoreV2) {
                """
                <table>
                  <tr data="/exam/phone/task-exam?examId=501" title="期中考试" status="1">
                    <td>期中考试</td><td></td><td>待考试</td>
                  </tr>
                  <tr data="/exam/phone/task-exam?examId=501" title="期中考试" status="1">
                    <td>期中考试</td><td></td><td>待考试</td>
                  </tr>
                </table>
                """.trimIndent()
            } else {
                """
                <table>
                  <tr data="/exam/phone/task-exam?examId=501" title="期中考试" status="4">
                    <td>期中考试</td><td>93.5分</td><td>已完成</td>
                  </tr>
                </table>
                """.trimIndent()
            }.toByteArray()
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/work/phone/task-work") { ex ->
            val html = """<html><body><p>截止时间：2026-12-28 23:59</p></body></html>""".toByteArray()
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/exam/phone/task-exam") { ex ->
            val html = """<html><body><p>截止时间：2026-12-29 16:00</p></body></html>""".toByteArray()
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.start()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=123; _uid=123" })
            val source = ChaoxingSource(http, apiBaseUrl = baseUrl)
            val fakeDao = InMemoryHomeworkDao()

            // Seed a pre-existing historical local EXAM row
            val oldExam = HomeworkTaskEntity(
                key = "EXAM|c1|#old999",
                courseId = "c1",
                courseName = "操作系统原理",
                clazzId = "cls1",
                subject = Subject.CS.code,
                type = TaskType.EXAM.wire,
                title = "历史期中考试",
                status = TaskStatus.GRADED.wire,
                statusText = "已完成",
                score = "91",
                url = "$baseUrl/exam/phone/task-exam?examId=999"
            )
            fakeDao.upsertTasks(listOf(oldExam))

            val engine = HomeworkSyncEngine(source, fakeDao, courseDelayMs = 0L, detailDelayMs = 0L)

            // 1. Full sync fetches BOTH works and exams, deduplicates duplicate exam rows, and preserves historical exam
            val res1 = engine.sync()
            assertFalse(res1.authExpired)
            assertEquals(1, workHits.get())
            assertEquals(1, examHits.get())
            assertNull(res1.workSyncError)
            assertNull(res1.examSyncError)
            assertEquals(3, res1.workCount)
            assertEquals(1, res1.examCount) // duplicate #501 collapsed into 1
            assertNotNull(fakeDao.getTask("WORK|c1|#101"))
            assertEquals(TaskStatus.SUBMITTED.wire, fakeDao.getTask("WORK|c1|#102")?.status)
            assertNotNull(fakeDao.getTask("EXAM|c1|#501"))
            assertNotNull("Historical local exam preserved untouched", fakeDao.getTask("EXAM|c1|#old999"))

            // Verify 「未完成」(TODO) filter strictly excludes SUBMITTED (#102) & GRADED (#103)
            val todoWorks = fakeDao.allTasks()
                .filter { it.type == TaskType.WORK.wire }
                .filter { TaskBuckets.effectiveStatus(it.toDomain(), 1_700_000_000_000L) == TaskStatus.TODO }
            assertEquals(listOf("WORK|c1|#101"), todoWorks.map { it.key })

            // 2. Re-sync updates #501 status & score in place (no duplicate), records status_history, keeps #old999
            examScoreV2 = true
            val res2 = engine.sync()
            assertEquals(TaskStatus.GRADED.wire, fakeDao.getTask("EXAM|c1|#501")?.status)
            assertEquals("93.5", fakeDao.getTask("EXAM|c1|#501")?.score)
            assertEquals(2, fakeDao.allTasks().count { it.type == TaskType.EXAM.wire })
            assertTrue(fakeDao.historyForTask("EXAM|c1|#501").isNotEmpty())
            assertFalse(res2.authExpired)

            // 3. Exam API fails (503) -> Homework sync MUST still succeed & cached exams remain untouched!
            failExams = true
            failWorks = false
            val resExamFail = engine.sync()
            assertNull(resExamFail.workSyncError)
            assertNotNull(resExamFail.examSyncError)
            assertEquals(3, resExamFail.workCount)
            assertEquals(2, fakeDao.allTasks().count { it.type == TaskType.EXAM.wire })

            // 4. Work API fails (500) -> Exam sync MUST still succeed & cached works remain untouched!
            failExams = false
            failWorks = true
            val resWorkFail = engine.sync()
            assertNotNull(resWorkFail.workSyncError)
            assertNull(resWorkFail.examSyncError)
            assertEquals(1, resWorkFail.examCount)
            assertNotNull(fakeDao.getTask("WORK|c1|#101"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun previewHtmlResolverAndDownloader_resolvesObjectIdDownloadsAtomicallyDedupesAndSurvivesLogout() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val sampleOid = "5f94b20c8b5c254e065a144c01db12b6"
        val pdfBytes = "%PDF-1.4\n%ChaoxingAttachmentTestPayload\n".toByteArray(Charsets.UTF_8)

        server.createContext("/ananas/modules/pub/preview.html") { ex ->
            val q = ex.requestURI.query.orEmpty()
            val html = if (q.contains("previewonly")) {
                "<html><head><title>仅在线预览</title></head><body><div class='viewer'>Online viewer without file URL</div></body></html>"
            } else {
                """
                <html>
                <head><title>附件预览</title></head>
                <body>
                  <script>
                    var oid = '$sampleOid';
                    var statusApi = '/ananas/status/' + oid;
                  </script>
                </body>
                </html>
                """.trimIndent()
            }.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/ananas/status/$sampleOid") { ex ->
            val json = """
                {
                  "objectid": "$sampleOid",
                  "filename": "实验四_进程调度指导书.pdf",
                  "size": ${pdfBytes.size},
                  "download": "$baseUrl/cdn/download?id=$sampleOid"
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }

        server.createContext("/cdn/download") { ex ->
            ex.responseHeaders.add("Content-Type", "application/pdf")
            ex.responseHeaders.add("Content-Disposition", "attachment; filename*=UTF-8''%E5%AE%9E%E9%AA%8C%E5%9B%9B_%E8%BF%9B%E7%A8%8B%E8%B0%83%E5%BA%A6%E6%8C%87%E5%AF%BC%E4%B9%A6.pdf")
            if (ex.requestMethod.equals("HEAD", ignoreCase = true)) {
                ex.responseHeaders.add("Content-Length", pdfBytes.size.toString())
                ex.sendResponseHeaders(200, -1)
                ex.responseBody.close()
            } else {
                ex.sendResponseHeaders(200, pdfBytes.size.toLong())
                ex.responseBody.use { it.write(pdfBytes) }
            }
        }

        server.start()
        val tempStorageDir = Files.createTempDirectory("hw_att_test").toFile()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=123; _uid=123" })
            val resolver = ChaoxingAttachmentResolver(http)
            val fakeDao = InMemoryHomeworkDao()
            val downloader = HomeworkAttachmentDownloader(tempStorageDir, http, resolver, fakeDao)

            val task = HomeworkTask(
                key = "WORK|c1|#101",
                courseId = "c1",
                courseName = "操作系统原理",
                clazzId = "cls1",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "实验四",
                status = TaskStatus.TODO,
                statusText = "未完成"
            )

            // 1. Preview URL with real status JSON -> resolves and downloads real PDF (NOT preview.html!)
            val previewUrl = "$baseUrl/ananas/modules/pub/preview.html?objectid=$sampleOid"
            assertTrue(resolver.isPreviewPageUrl(previewUrl))
            val att = HomeworkAttachment(
                id = ChaoxingDetailParser.stableAttachmentId(sampleOid, previewUrl),
                taskKey = task.key,
                name = "学习通附件_5f94b2",
                url = previewUrl,
                objectId = sampleOid
            )

            val out1 = downloader.download(task, att)
            assertTrue("Expected Saved outcome, got $out1", out1 is AttachmentDownloadOutcome.Saved)
            val saved1 = (out1 as AttachmentDownloadOutcome.Saved).file
            assertFalse(out1.alreadyExisted)
            assertEquals("实验四_进程调度指导书.pdf", saved1.fileName)
            assertEquals(AttachmentFileType.PDF, saved1.fileType)
            assertEquals(sampleOid, saved1.objectId)
            assertEquals("操作系统原理", saved1.courseName)
            assertEquals("实验四", saved1.taskTitle)
            assertTrue(File(saved1.localPath).exists())
            assertEquals(pdfBytes.size.toLong(), File(saved1.localPath).length())
            // Temp folder must have zero leftover `.part` files
            val leftoverParts = File(tempStorageDir, ".tmp").listFiles().orEmpty()
            assertTrue("No leftover .part temp files allowed", leftoverParts.isEmpty())

            // 2. Second download of same attachment deduplicates cleanly without creating duplicate file
            val out2 = downloader.download(task, att)
            assertTrue(out2 is AttachmentDownloadOutcome.Saved)
            assertTrue((out2 as AttachmentDownloadOutcome.Saved).alreadyExisted)
            assertEquals(saved1.localPath, out2.file.localPath)
            assertEquals(1, fakeDao.allLocalFiles().size)

            // 3. Clearing remote homework cache (e.g. logout/re-sync) MUST NOT delete saved local file!
            fakeDao.clearAllUserHomeworkData()
            assertEquals(1, fakeDao.allLocalFiles().size)
            assertTrue(File(saved1.localPath).exists())

            // 4. Preview-only page with NO downloadable resource -> NEVER saves HTML, returns clear PreviewOnly / Failed
            val previewOnlyAtt = HomeworkAttachment(
                id = "oid_previewonly999",
                taskKey = task.key,
                name = "在线文档",
                url = "$baseUrl/ananas/modules/pub/preview.html?objectid=previewonly999",
                objectId = "previewonly999"
            )
            val resolvedOnly = resolver.resolve(previewOnlyAtt)
            assertTrue(resolvedOnly is AttachmentResolveResult.PreviewOnly)
            val failedOut = downloader.download(task, previewOnlyAtt)
            assertTrue(failedOut is AttachmentDownloadOutcome.Failed)
            assertEquals(1, fakeDao.allLocalFiles().size)
        } finally {
            server.stop(0)
            tempStorageDir.deleteRecursively()
        }
    }

    @Test
    fun chaoxingCookieVault_buildsSecureMultiDomainDirectivesAndBlocksUnrelatedHosts() {
        val raw = "Cookie: UID=10086; _uid=10086; vc3=secret_token_val; fid=555; uf=uf_hash_val"
        val directives = ChaoxingCookieVault.buildWebViewCookieDirectives(
            cookie = raw,
            extraTargetUrl = "https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork"
        )
        assertTrue(directives.isNotEmpty())
        val origins = directives.map { it.first }.toSet()
        assertTrue("Must inject for mooc1.chaoxing.com", "https://mooc1.chaoxing.com" in origins)
        assertTrue("Must inject for mooc.chaoxing.com", "https://mooc.chaoxing.com" in origins)
        assertTrue("Must inject for chaoxing.com", "https://chaoxing.com" in origins)
            assertTrue(
            "Must include wildcard .chaoxing.com Domain + Secure + SameSite=None + Path=/",
            directives.any { (origin, hdr) ->
                origin == "https://chaoxing.com" &&
                    hdr.contains("Domain=.chaoxing.com") &&
                    hdr.contains("Path=/") &&
                    hdr.contains("Secure") &&
                    hdr.contains("SameSite=None")
            }
        )
        assertTrue("Must inject for preview CDN cs-ans.chaoxing.com", "https://cs-ans.chaoxing.com" in origins)
        assertTrue("Must inject for preview CDN s3.ananas.chaoxing.com", "https://s3.ananas.chaoxing.com" in origins)
        assertTrue(ChaoxingWebActivity.isAttachmentPreviewUrl("https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid=abc"))
        assertFalse(ChaoxingWebActivity.isAttachmentPreviewUrl("https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?courseId=1"))

        // Strict domain security: unrelated or spoofed hosts must NEVER receive Chaoxing cookies
        assertTrue(ChaoxingCookieVault.isChaoxingUrl("https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork"))
        assertTrue(ChaoxingCookieVault.isChaoxingUrl("https://mooc.chaoxing.com/course/1"))
        assertTrue(ChaoxingCookieVault.isChaoxingUrl("https://chaoxing.com/"))
        assertFalse(ChaoxingCookieVault.isChaoxingUrl("https://evil-chaoxing.com/steal"))
        assertFalse(ChaoxingCookieVault.isChaoxingUrl("https://chaoxing.com.attacker.test/"))
        assertFalse(ChaoxingCookieVault.isAllowedCookieTarget("https://example.org/file"))

        // Redacted summary never exposes raw secrets
        val summary = ChaoxingCookieVault.redactedSummary(raw)
        assertFalse(summary.contains("secret_token_val"))
        assertFalse(summary.contains("uf_hash_val"))
    }

    @Test
    fun workUrlBuilderAndSource_generatesExactDoHomeWorkUrlsPerTaskAndRejectsIncomplete() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        // Homework 1: entry HTML supplies missing oldWorkId & enc
        server.createContext("/work/phone/entry1") { ex ->
            val html = """
                <html><body>
                  <input type="hidden" name="courseId" value="20001" />
                  <input type="hidden" name="workId" value="30001" />
                  <input type="hidden" name="cpi" value="40001" />
                  <input type="hidden" name="workAnswerId" value="50001" />
                  <input type="hidden" name="classId" value="60001" />
                  <input type="hidden" name="oldWorkId" value="old_hash_alpha" />
                  <input type="hidden" name="enc" value="enc+alpha/1=" />
                </body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        // Homework 2: live entry page carrying fresh params
        server.createContext("/work/phone/work") { ex ->
            val html = """
                <html><body>
                  <form id="form1"><div class="TiMu"><div class="Zy_TItle">请简述TCP三次握手过程</div></div></form>
                </body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        // Homework 2: incomplete entry HTML missing enc & oldWorkId
        server.createContext("/work/phone/entry_broken") { ex ->
            val html = "<html><body><p>暂无参数</p></body></html>".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.start()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=1; _uid=1; vc3=abc" })
            val source = ChaoxingSource(http, apiBaseUrl = baseUrl)

            val task1 = HomeworkTask(
                key = "WORK|20001|#30001",
                courseId = "20001",
                courseName = "数据结构",
                clazzId = "60001",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "实验一",
                status = TaskStatus.TODO,
                statusText = "未完成",
                url = "$baseUrl/work/phone/entry1?courseId=20001&workId=30001&classId=60001",
                cpi = "40001"
            )
            val task2 = HomeworkTask(
                key = "WORK|20002|#30002",
                courseId = "20002",
                courseName = "计算机网络",
                clazzId = "60002",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "实验二",
                status = TaskStatus.TODO,
                statusText = "未完成",
                url = "$baseUrl/work/phone/work?courseId=20002&workId=30002&cpi=40002&workAnswerId=50002&classId=60002&oldWorkId=old_beta&enc=enc_beta_99",
                cpi = "40002",
                workId = "30002",
                workAnswerId = "50002",
                oldWorkId = "old_beta",
                workEnc = "enc_beta_99"
            )
            val incompleteTask = HomeworkTask(
                key = "WORK|20003|#30003",
                courseId = "20003",
                courseName = "算法分析",
                clazzId = "60003",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "缺失参数作业",
                status = TaskStatus.TODO,
                statusText = "未完成",
                url = "$baseUrl/work/phone/entry_broken?courseId=20003&workId=30003"
            )

            val res1 = source.resolveOpenUrlResult(task1)
            assertTrue("Expected Ready for task1, got $res1", res1 is ResolveOpenUrlOutcome.Ready)
            val url1 = (res1 as ResolveOpenUrlOutcome.Ready).url
            assertEquals(
                "https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?" +
                    "courseId=20001&workId=30001&cpi=40001&workAnswerId=50001&classId=60001" +
                    "&oldWorkId=old_hash_alpha&mooc=1&msgId=0&source=0&checkIntegrity=true&enc=enc%2Balpha%2F1%3D",
                url1
            )

            val res2 = source.resolveOpenUrlResult(task2)
            assertTrue("Expected Ready for task2, got $res2", res2 is ResolveOpenUrlOutcome.Ready)
            val url2 = (res2 as ResolveOpenUrlOutcome.Ready).url
            assertEquals(
                "https://mooc1.chaoxing.com/mooc-ans/work/phone/doHomeWork?" +
                    "courseId=20002&workId=30002&cpi=40002&workAnswerId=50002&classId=60002" +
                    "&oldWorkId=old_beta&mooc=1&msgId=0&source=0&checkIntegrity=true&enc=enc_beta_99",
                url2
            )
            assertFalse("Different homeworks must never share URLs", url1 == url2)

            val resIncomplete = source.resolveOpenUrlResult(incompleteTask)
            assertTrue("Missing critical params must return Incomplete instead of bogus URL", resIncomplete is ResolveOpenUrlOutcome.Incomplete)
            val missing = (resIncomplete as ResolveOpenUrlOutcome.Incomplete).missingFields
            assertTrue("Must report missing enc", "enc" in missing)
            assertTrue("Must report missing oldWorkId", "oldWorkId" in missing)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun staleHomeworkUrl_refetchesFreshEntryFromWorkListAndNeverMixesTasks() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        // Stale old DB URL returns 404 (expired)
        server.createContext("/work/phone/stale_expired") { ex ->
            val body = "参数错误，链接已失效".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(404, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        // Live mobile H5 workList returns TWO distinct homeworks for the same course
        server.createContext("/phone/moocAnalysis/workList") { ex ->
            val html = """
                <html><body>
                  <dl>
                    <dt data="/work/phone/fresh_entry_30001?courseId=20001&workId=30001&classId=60001" status="1">
                      <h3>数据结构实验一</h3><b>未交</b>
                    </dt>
                    <dt data="/work/phone/fresh_entry_30099?courseId=20001&workId=30099&classId=60001" status="1">
                      <h3>数据结构实验二</h3><b>未交</b>
                    </dt>
                  </dl>
                </body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        // Fresh entry page for 30001 yields brand-new enc & oldWorkId
        server.createContext("/work/phone/fresh_entry_30001") { ex ->
            val html = """
                <html><body>
                  <input type="hidden" name="courseId" value="20001" />
                  <input type="hidden" name="workId" value="30001" />
                  <input type="hidden" name="cpi" value="40001" />
                  <input type="hidden" name="workAnswerId" value="50001" />
                  <input type="hidden" name="classId" value="60001" />
                  <input type="hidden" name="oldWorkId" value="fresh_old_30001" />
                  <input type="hidden" name="enc" value="fresh_enc_2026_ok" />
                </body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.start()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=1; _uid=1; vc3=abc" })
            val source = ChaoxingSource(http, apiBaseUrl = baseUrl)

            val staleTask = HomeworkTask(
                key = "WORK|20001|#30001",
                courseId = "20001",
                courseName = "数据结构",
                clazzId = "60001",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "数据结构实验一",
                status = TaskStatus.TODO,
                statusText = "未交",
                url = "$baseUrl/work/phone/stale_expired?courseId=20001&workId=30001",
                answerUrl = "$baseUrl/work/phone/stale_expired?enc=expired_old_enc",
                workId = "30001",
                workEnc = "expired_old_enc"
            )

            val outcome = source.resolveOpenUrlResult(staleTask)
            assertTrue("Expected Ready after fresh workList re-fetch, got $outcome", outcome is ResolveOpenUrlOutcome.Ready)
            val ready = outcome as ResolveOpenUrlOutcome.Ready
            assertTrue("Must use freshly fetched enc, not stale DB enc", ready.url.contains("enc=fresh_enc_2026_ok"))
            assertTrue("Must preserve exact workId=30001", ready.url.contains("workId=30001"))
            assertFalse("Must NEVER borrow sibling homework 30099", ready.url.contains("30099"))
            assertTrue(
                ChaoxingParsers.isValidChaoxingTaskUrl(ready.url, TaskType.WORK, expectedCourseId = "20001", expectedWorkId = "30001")
            )
            assertFalse(
                "Cross-homework workId must fail validation",
                ChaoxingParsers.isValidChaoxingTaskUrl(ready.url, TaskType.WORK, expectedCourseId = "20001", expectedWorkId = "30099")
            )
            assertFalse(
                "Non-Chaoxing host must fail validation",
                ChaoxingParsers.isValidChaoxingTaskUrl("https://evil.example.com/mooc-ans/work/phone/doHomeWork?workId=30001")
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun strictDomQuestionParser_extractsOnlyQuestionContentPreservesFormulasTablesAndContentPngs() {
        val html = """
            <html>
              <body>
                <header class="topbar">
                  <img src="https://mooc1.chaoxing.com/static/images/logo.png" alt="学习通Logo" />
                  <nav class="breadcrumb">首页 > 计算机组成原理 > 作业详情</nav>
                  <div class="work-info">发布时间：2026-10-01 截止时间：2026-10-15 教师：王教授 班级：软工1班</div>
                  <img src="https://mooc1.chaoxing.com/mooc-ans/images/bg_header.png" class="banner" />
                </header>

                <form id="form1">
                  <div class="singleQuesId TiMu newTiMu" typename="单选题">
                    <div class="Zy_TItle">
                      <span class="colorShallow">(单选题, 10分)</span>
                      <div class="clearfix">
                        1. 已知质能方程 <script type="math/tex">E=mc^2</script> 与表达式 x<sup>2</sup> + y<sub>1</sub> = 1，请观察电路图：
                        <img src="https://p.ananas.chaoxing.com/star3/origin/circuit_diagram.png" width="420" height="240" />
                        <img src="https://mooc1.chaoxing.com/mooc-ans/images/icon_help.png" width="16" height="16" />
                      </div>
                    </div>
                    <ul class="Zy_ulTop">
                      <li><i class="fl">A.</i><a class="fl">能量守恒</a></li>
                      <li><i class="fl">B.</i><a class="fl">动量守恒</a></li>
                    </ul>
                    <div class="mark_score">得分：10分</div>
                    <div class="stuAnswer">未作答</div>
                    <button class="saveBtn">暂存</button>
                  </div>

                  <div class="singleQuesId TiMu newTiMu" typename="多选题">
                    <div class="Zy_TItle">
                      <div class="clearfix">
                        2. 根据下方真值表判断逻辑关系：
                        <table>
                          <tr><th>A</th><th>B</th><th>Y</th></tr>
                          <tr><td>1</td><td>0</td><td>1</td></tr>
                        </table>
                      </div>
                    </div>
                    <ul class="Zy_ulTop">
                      <li><i class="fl">A.</i><a class="fl">或门</a></li>
                      <li><i class="fl">B.</i><a class="fl"><img src="https://p.ananas.chaoxing.com/star3/origin/opt_b.png" width="180" height="120" /></a></li>
                    </ul>
                  </div>

                  <div class="singleQuesId TiMu newTiMu" typename="简答题">
                    <div class="Zy_TItle">
                      <div class="clearfix">
                        3. 请结合附件完成实验报告。<span style="display:none">隐藏无效提示词</span>
                      </div>
                    </div>
                    <iframe class="attach-iframe" module="insertAttach" objectid="oid1234567890" filename="实验模板.docx" filetype="docx"></iframe>
                    <div class="edui-toolbar"><button>加粗</button></div>
                  </div>

                  <div class="singleQuesId TiMu newTiMu">
                    <span class="custom-unknown-widget">特殊交互题原始片段内容</span>
                  </div>
                </form>

                <footer>
                  <a href="https://mooc1.chaoxing.com/static/images/footer_decor.png">装饰图</a>
                  <button class="submitBtn">提交作业</button>
                  <button class="backBtn">返回</button>
                </footer>
              </body>
            </html>
        """.trimIndent()

        val parsed = ChaoxingDetailParser.parse("WORK|c1|#900", html, ChaoxingParsers.MOOC_WEB_BASE)
        assertEquals("Must extract all 4 structured questions in exact order", 4, parsed.questions.size)

        val q1 = parsed.questions[0]
        assertEquals(QuestionType.SINGLE_CHOICE, q1.questionType)
        assertTrue("Must keep MathJax formula", q1.stem.contains("E=mc^2"))
        assertTrue("Must keep sup/sub", q1.stem.contains("x^2") && q1.stem.contains("y_1"))
        assertFalse("Must exclude header/nav/time/teacher noise", q1.stem.contains("首页") || q1.stem.contains("王教授"))
        assertFalse("Must exclude score/status/button noise", q1.stem.contains("暂存") || q1.stem.contains("未作答") || q1.stem.contains("得分"))
        assertEquals("Must keep real content diagram PNG and drop 16x16 icon PNG", listOf("https://p.ananas.chaoxing.com/star3/origin/circuit_diagram.png"), q1.imageUrls)
        assertEquals(2, q1.options.size)
        assertEquals("A", q1.options[0].label)
        assertEquals("能量守恒", q1.options[0].content)

        val q2 = parsed.questions[1]
        assertEquals(QuestionType.MULTI_CHOICE, q2.questionType)
        assertTrue("Must preserve table header row", q2.stem.contains("A | B | Y"))
        assertTrue("Must preserve table data row", q2.stem.contains("1 | 0 | 1"))
        assertEquals(2, q2.options.size)
        assertEquals("Option B image PNG must stay strictly bound to Option B", listOf("https://p.ananas.chaoxing.com/star3/origin/opt_b.png"), q2.options[1].imageUrls)

        val q3 = parsed.questions[2]
        assertEquals(QuestionType.SHORT_ANSWER, q3.questionType)
        assertTrue(q3.stem.contains("请结合附件完成实验报告"))
        assertFalse("Must strip hidden display:none elements", q3.stem.contains("隐藏无效提示词"))
        assertFalse("Must strip editor toolbar buttons", q3.stem.contains("加粗"))

        val q4 = parsed.questions[3]
        assertTrue("Unrecognized question block must be preserved instead of dropped", q4.stem.contains("特殊交互题原始片段内容"))
        assertTrue("Must flag parse anomaly when unrecognized", q4.extraHint.orEmpty().contains("解析异常") || q4.typeLabel.isNotBlank())

        // Attachments strictly separated: ONLY the real attach-iframe DOCX, zero page logo/banner/footer PNGs!
        assertEquals(1, parsed.attachments.size)
        assertEquals("oid1234567890", parsed.attachments[0].objectId)
        assertEquals("实验模板.docx", parsed.attachments[0].name)
        assertEquals(AttachmentFileType.WORD, parsed.attachments[0].fileType)
    }

    @Test
    fun attachIframeDomExtraction_readsMultipleAttachmentsAndBuildsPreviewUrls() {
        val html = """
            <html><body>
              <div class="question">
                <iframe class="attach-iframe" module="insertAttach" objectid="5f94b20c8b5c254e065a144c01db12b6" filename="实验指导书.docx" filetype="docx"></iframe>
                <iframe class="attach-iframe" module="insertAttach" objectid="9a11b22c3d44e55f6677889900aabbcc" filename="数据集说明.pdf" filetype="pdf"></iframe>
              </div>
            </body></html>
        """.trimIndent()

        val parsed = ChaoxingDetailParser.extractAttachments("WORK|c1|#1", html, ChaoxingParsers.MOOC_WEB_BASE)
        assertEquals(2, parsed.size)
        assertEquals("5f94b20c8b5c254e065a144c01db12b6", parsed[0].objectId)
        assertEquals("实验指导书.docx", parsed[0].name)
        assertEquals(AttachmentFileType.WORD, parsed[0].fileType)
        assertEquals(
            "https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid=5f94b20c8b5c254e065a144c01db12b6",
            parsed[0].url
        )

        assertEquals("9a11b22c3d44e55f6677889900aabbcc", parsed[1].objectId)
        assertEquals("数据集说明.pdf", parsed[1].name)
        assertEquals(AttachmentFileType.PDF, parsed[1].fileType)
        assertEquals(
            "https://mooc1.chaoxing.com/ananas/modules/pub/preview.html?objectid=9a11b22c3d44e55f6677889900aabbcc",
            parsed[1].url
        )

        // Verify WebView JS DOM bridge parser produces identical canonical preview URLs
        val bridgeJson = """
            [
              {"objectid":"5f94b20c8b5c254e065a144c01db12b6","filename":"实验指导书.docx","filetype":"docx"},
              {"objectid":"9a11b22c3d44e55f6677889900aabbcc","filename":"数据集说明.pdf","filetype":"pdf"}
            ]
        """.trimIndent()
        val fromBridge = ChaoxingWebActivity.parseDetectedAttachmentsJson(bridgeJson, "WORK|c1|#1")
        assertEquals(2, fromBridge.size)
        assertEquals(parsed[0].url, fromBridge[0].url)
        assertEquals(parsed[1].url, fromBridge[1].url)
    }

    @Test
    fun previewImageSaver_savesAllMultiPagePreviewImagesDedupesAndRejectsHtmlOrDocx() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val multiOid = "5f94b20c8b5c254e065a144c01db12b6"
        val badOid = "bad00000000000000000000000000001"
        val validPngBytes = ByteArray(128).apply {
            this[0] = 0x89.toByte(); this[1] = 0x50; this[2] = 0x4E; this[3] = 0x47
            this[4] = 0x0D; this[5] = 0x0A; this[6] = 0x1A; this[7] = 0x0A
            for (i in 8 until size) this[i] = (i and 0xFF).toByte()
        }
        val fakeDocxBytes = ByteArray(128).apply {
            this[0] = 0x50; this[1] = 0x4B; this[2] = 0x03; this[3] = 0x04
        }

        server.createContext("/ananas/modules/pub/preview.html") { ex ->
            val q = ex.requestURI.query.orEmpty()
            val html = if (q.contains(badOid)) {
                "<html><body><img src='$baseUrl/bad/docx_disguised' /><p>错误页面</p></body></html>"
            } else {
                "<html><body><script>var api='/ananas/status/' + '$multiOid';</script></body></html>"
            }.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }

        server.createContext("/doc/thumb/") { ex ->
            val pageBytes = validPngBytes.copyOf().apply {
                this[120] = ex.requestURI.path.last().code.toByte()
            }
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.sendResponseHeaders(200, pageBytes.size.toLong())
            ex.responseBody.use { it.write(pageBytes) }
        }

        server.createContext("/bad/docx_disguised") { ex ->
            ex.responseHeaders.add("Content-Type", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            ex.sendResponseHeaders(200, fakeDocxBytes.size.toLong())
            ex.responseBody.use { it.write(fakeDocxBytes) }
        }

        server.start()
        val tempDir = Files.createTempDirectory("preview_img_test").toFile()
        try {
            val http = ChaoxingHttp(cookieProvider = { "UID=10; _uid=10; vc3=tok" })
            val dao = InMemoryHomeworkDao()
            val saver = ChaoxingPreviewImageSaver(tempDir, http, dao)

            val task = HomeworkTask(
                key = "WORK|c9|#88",
                courseId = "c9",
                courseName = "操作系统原理",
                clazzId = "cls9",
                subject = Subject.CS,
                type = TaskType.WORK,
                title = "实验四",
                status = TaskStatus.TODO,
                statusText = "未完成"
            )

            // 1. Verify status JSON multi-page expansion ignores raw DOCX `download` field
            val expandedUrls = ChaoxingPreviewImageSaver.extractPreviewImageUrlsFromStatusJson(
                """{"pagenum":3,"thumb":"$baseUrl/doc/thumb/1.png","download":"$baseUrl/bad/docx_disguised"}""",
                baseUrl
            )
            assertEquals(
                listOf("$baseUrl/doc/thumb/1.png", "$baseUrl/doc/thumb/2.png", "$baseUrl/doc/thumb/3.png"),
                expandedUrls
            )

            // 2. Strict image validator rejects HTML, PDF, and DOCX while accepting valid PNG
            assertNotNull(saver.validateImageBytes(validPngBytes, "image/png"))
            assertNull(saver.validateImageBytes(fakeDocxBytes, "application/octet-stream"))
            assertNull(saver.validateImageBytes("%PDF-1.7\n1 0 obj\n".padEnd(100, ' ').toByteArray(), "application/pdf"))
            assertNull(saver.validateImageBytes("<!doctype html><html><body>403 Forbidden</body></html>".padEnd(100, ' ').toByteArray(), "text/html"))

            // 3. Disguised DOCX fails cleanly without saving corrupt file
            val badAtt = HomeworkAttachment(
                id = "oid_$badOid",
                taskKey = task.key,
                name = "实验四指导书.docx",
                url = "$baseUrl/ananas/modules/pub/preview.html?objectid=$badOid",
                objectId = null,
                fileType = AttachmentFileType.WORD
            )
            val rejectedOutcome = saver.savePreviewImages(task, badAtt)
            assertTrue("Disguised DOCX must fail cleanly", rejectedOutcome is PreviewImageSaveOutcome.Failed)
            assertEquals(0, dao.allLocalFiles().size)

            // 4. Multi-page Canvas/DOM render capture saves ALL pages with full metadata & deduplicates
            val saverWithRendered = ChaoxingPreviewImageSaver(
                storageDir = tempDir,
                http = http,
                dao = dao,
                webViewFallback = {
                    listOf(
                        ValidatedImagePayload(validPngBytes, "image/png", "png"),
                        ValidatedImagePayload(validPngBytes.copyOf().apply { this[100] = 77 }, "image/png", "png")
                    )
                }
            )
            val savedOut = saverWithRendered.savePreviewImages(task, badAtt)
            assertTrue("Expected Saved outcome, got $savedOut", savedOut is PreviewImageSaveOutcome.Saved)
            val savedFiles = (savedOut as PreviewImageSaveOutcome.Saved).files
            assertFalse(savedOut.alreadyExisted)
            assertEquals(2, savedFiles.size)
            assertEquals(LocalFileOrigin.HOMEWORK_PREVIEW, savedFiles[0].fileOrigin)
            assertEquals(AttachmentFileType.IMAGE, savedFiles[0].fileType)
            assertEquals("实验四指导书.docx", savedFiles[0].originalFileName)
            assertEquals(AttachmentFileType.WORD.wire, savedFiles[0].originalFileType)
            assertEquals(1, savedFiles[0].previewPageIndex)
            assertEquals(2, savedFiles[0].previewPageCount)
            assertEquals(2, savedFiles[1].previewPageIndex)
            assertEquals("操作系统原理", savedFiles[0].courseName)
            assertEquals(normalizeCourseLinkKey("操作系统原理"), savedFiles[0].linkedCourseKey)
            assertTrue(File(savedFiles[0].localPath).exists())
            assertTrue(File(savedFiles[1].localPath).exists())

            val dupOut = saverWithRendered.savePreviewImages(task, badAtt)
            assertTrue(dupOut is PreviewImageSaveOutcome.Saved)
            assertTrue((dupOut as PreviewImageSaveOutcome.Saved).alreadyExisted)
            assertEquals(2, dao.allLocalFiles().size)

            // 5. Verify Homework Collection grouping: 1 Collection per homework with multiple distinct attachments & ordered pages
            val cols = dao.allHomeworkCollections()
            assertEquals("Same homework must create exactly 1 Collection", 1, cols.size)
            assertEquals(task.key, cols[0].taskKey)
            assertEquals(Subject.CS.code, cols[0].subjectCode)
            val secondAtt = HomeworkAttachment(
                id = "oid_second_attach",
                taskKey = task.key,
                name = "参考代码.pdf",
                url = "$baseUrl/ananas/modules/pub/preview.html?objectid=$badOid",
                objectId = "second_oid_123456",
                fileType = AttachmentFileType.PDF
            )
            val savedSecond = saverWithRendered.savePreviewImages(task, secondAtt)
            assertTrue(savedSecond is PreviewImageSaveOutcome.Saved)
            assertEquals("Second attachment in same homework must reuse the SAME Collection", 1, dao.allHomeworkCollections().size)
            val colAtts = dao.getCollectionAttachments(cols[0].collectionId)
            assertEquals("Two attachments must remain cleanly separated inside the Collection", 2, colAtts.size)
            assertEquals(0, colAtts[0].orderIndex)
            assertEquals(1, colAtts[1].orderIndex)
            assertEquals(2, dao.getPagesForCollectionAttachment(colAtts[0].collectionAttachmentId).size)
            assertEquals(listOf(1, 2), dao.getPagesForCollectionAttachment(colAtts[0].collectionAttachmentId).map { it.pageIndex })

            // 6. Course association update persists cleanly
            dao.updateLocalFileCourseAssociation(savedFiles[0].localFileId, "c_new", "计算机组成原理", normalizeCourseLinkKey("计算机组成原理"))
            assertEquals("计算机组成原理", dao.getLocalFile(savedFiles[0].localFileId)?.courseName)
            assertEquals(normalizeCourseLinkKey("计算机组成原理"), dao.getLocalFile(savedFiles[0].localFileId)?.linkedCourseKey)
        } finally {
            server.stop(0)
            tempDir.deleteRecursively()
        }
    }

    /** Lightweight in-memory [HomeworkDao] for fast deterministic JVM sync & download tests. */
    private class InMemoryHomeworkDao : HomeworkDao {
        private val courses = LinkedHashMap<String, ChaoxingCourseEntity>()
        private val tasks = LinkedHashMap<String, HomeworkTaskEntity>()
        private val history = mutableListOf<StatusHistoryEntity>()
        private val questions = LinkedHashMap<Pair<String, Int>, HomeworkQuestionEntity>()
        private val attachments = LinkedHashMap<Pair<String, String>, HomeworkAttachmentEntity>()
        private val localFiles = LinkedHashMap<String, LocalFileEntity>()
        private val homeworkCollections = LinkedHashMap<String, HomeworkCollectionEntity>()
        private val collectionAttachments = LinkedHashMap<String, CollectionAttachmentEntity>()
        private val collectionPages = LinkedHashMap<String, CollectionPreviewPageEntity>()
        private var reminderConfig: CourseReminderConfigEntity? = null
        private val triggeredReminders = LinkedHashMap<String, TriggeredCourseReminderEntity>()
        private val scheduledAlarms = LinkedHashMap<String, ScheduledCourseAlarmEntity>()
        private val widgetStates = LinkedHashMap<Int, ScheduleWidgetStateEntity>()
        private val calendarExports = LinkedHashMap<String, CalendarExportEventEntity>()

        override fun observeCourses(): Flow<List<ChaoxingCourseEntity>> = MutableStateFlow(courses.values.toList())
        override suspend fun allCourses(): List<ChaoxingCourseEntity> = courses.values.toList()
        override suspend fun upsertCourses(list: List<ChaoxingCourseEntity>) { list.forEach { courses[it.id] = it } }

        override fun observeTasks(): Flow<List<HomeworkTaskEntity>> = MutableStateFlow(tasks.values.toList())
        override suspend fun allTasks(): List<HomeworkTaskEntity> = tasks.values.toList()
        override suspend fun getTask(key: String): HomeworkTaskEntity? = tasks[key]
        override suspend fun upsertTasks(list: List<HomeworkTaskEntity>) { list.forEach { tasks[it.key] = it } }
        override suspend fun deletePreviewDemoTasks() { tasks.entries.removeIf { it.value.isPreviewDemo != 0 } }
        override suspend fun pruneOrphanQuestions() { questions.entries.removeIf { it.key.first !in tasks } }
        override suspend fun pruneOrphanAttachments() { attachments.entries.removeIf { it.key.first !in tasks } }
        override suspend fun deleteStaleTasksInCourse(courseId: String, keepKeys: List<String>) {
            val keep = keepKeys.toSet()
            tasks.entries.removeIf {
                it.value.courseId == courseId &&
                    it.value.type == TaskType.WORK.wire &&
                    it.key !in keep &&
                    it.value.isPreviewDemo == 0
            }
        }
        override suspend fun deleteAllTasksInCourse(courseId: String) {
            tasks.entries.removeIf {
                it.value.courseId == courseId &&
                    it.value.type == TaskType.WORK.wire &&
                    it.value.isPreviewDemo == 0
            }
        }
        override suspend fun addHistory(entry: StatusHistoryEntity) { history.add(entry) }
        override suspend fun historyForTask(taskKey: String): List<StatusHistoryEntity> = history.filter { it.taskKey == taskKey }
        override fun observeAllQuestions(): Flow<List<HomeworkQuestionEntity>> = MutableStateFlow(questions.values.toList())
        override suspend fun getQuestionsForTask(taskKey: String): List<HomeworkQuestionEntity> =
            questions.values.filter { it.taskKey == taskKey }.sortedBy { it.orderIndex }
        override suspend fun deleteQuestionsForTask(taskKey: String) { questions.entries.removeIf { it.key.first == taskKey } }
        override suspend fun upsertQuestions(list: List<HomeworkQuestionEntity>) {
            list.forEach { questions[it.taskKey to it.orderIndex] = it }
        }
        override fun observeAllAttachments(): Flow<List<HomeworkAttachmentEntity>> = MutableStateFlow(attachments.values.toList())
        override suspend fun getAttachmentsForTask(taskKey: String): List<HomeworkAttachmentEntity> =
            attachments.values.filter { it.taskKey == taskKey }
        override suspend fun upsertAttachments(list: List<HomeworkAttachmentEntity>) {
            list.forEach { attachments[it.taskKey to it.attachmentId] = it }
        }
        override fun observeLocalFiles(): Flow<List<LocalFileEntity>> = MutableStateFlow(localFiles.values.toList())
        override suspend fun allLocalFiles(): List<LocalFileEntity> = localFiles.values.toList()
        override suspend fun getLocalFile(localFileId: String): LocalFileEntity? = localFiles[localFileId]
        override suspend fun findLocalFileByObjectId(objectId: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.objectId == objectId }
        override suspend fun findLocalFilesByObjectId(objectId: String): List<LocalFileEntity> =
            localFiles.values.filter { it.objectId == objectId }.sortedBy { it.previewPageIndex }
        override suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.attachmentId == attachmentId }
        override suspend fun findLocalFilesByAttachmentId(attachmentId: String): List<LocalFileEntity> =
            localFiles.values.filter { it.attachmentId == attachmentId }.sortedBy { it.previewPageIndex }
        override suspend fun findLocalFileByContentUri(contentUri: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.contentUri.isNotBlank() && it.contentUri == contentUri }
        override suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.sha256.isNotBlank() && it.sha256 == sha256 }
        override suspend fun upsertLocalFile(entity: LocalFileEntity) { localFiles[entity.localFileId] = entity }
        override suspend fun upsertLocalFiles(entities: List<LocalFileEntity>) {
            entities.forEach { localFiles[it.localFileId] = it }
        }
        override suspend fun updateLocalFileAssociations(
            localFileId: String,
            courseId: String,
            courseName: String,
            linkedCourseKey: String,
            subjectCode: String,
            taskKey: String,
            taskTitle: String
        ) {
            localFiles[localFileId]?.let { existing ->
                localFiles[localFileId] = existing.copy(
                    courseId = courseId,
                    courseName = courseName,
                    linkedCourseKey = linkedCourseKey,
                    subjectCode = subjectCode,
                    taskKey = taskKey,
                    taskTitle = taskTitle
                )
            }
        }
        override suspend fun updateLocalFileCourseAssociation(
            localFileId: String,
            courseId: String,
            courseName: String,
            linkedCourseKey: String
        ) {
            localFiles[localFileId]?.let { existing ->
                localFiles[localFileId] = existing.copy(
                    courseId = courseId,
                    courseName = courseName,
                    linkedCourseKey = linkedCourseKey
                )
            }
        }
        override suspend fun updateTaskWorkParams(
            key: String,
            cpi: String,
            workId: String,
            workAnswerId: String,
            oldWorkId: String,
            workEnc: String,
            answerUrl: String,
            updatedAt: Long
        ) {
            tasks[key]?.let { existing ->
                tasks[key] = existing.copy(
                    cpi = cpi,
                    workId = workId,
                    workAnswerId = workAnswerId,
                    oldWorkId = oldWorkId,
                    workEnc = workEnc,
                    answerUrl = answerUrl,
                    updatedAt = updatedAt
                )
            }
        }
        override suspend fun deleteLocalFileById(localFileId: String) { localFiles.remove(localFileId) }
        override suspend fun deleteLocalFilesByIds(localFileIds: List<String>) { localFileIds.forEach { localFiles.remove(it) } }
        override fun observeHomeworkCollections(): Flow<List<HomeworkCollectionEntity>> =
            MutableStateFlow(homeworkCollections.values.sortedByDescending { it.updatedAt })
        override suspend fun allHomeworkCollections(): List<HomeworkCollectionEntity> =
            homeworkCollections.values.sortedByDescending { it.updatedAt }
        override suspend fun getHomeworkCollectionByTaskKey(taskKey: String): HomeworkCollectionEntity? =
            homeworkCollections.values.firstOrNull { it.taskKey == taskKey }
        override suspend fun getHomeworkCollectionById(collectionId: String): HomeworkCollectionEntity? =
            homeworkCollections[collectionId]
        override suspend fun upsertHomeworkCollection(collection: HomeworkCollectionEntity) {
            homeworkCollections[collection.collectionId] = collection
        }
        override suspend fun deleteHomeworkCollectionById(collectionId: String) { homeworkCollections.remove(collectionId) }
        override fun observeAllCollectionAttachments(): Flow<List<CollectionAttachmentEntity>> =
            MutableStateFlow(collectionAttachments.values.sortedWith(compareBy({ it.collectionId }, { it.orderIndex })))
        override suspend fun getCollectionAttachments(collectionId: String): List<CollectionAttachmentEntity> =
            collectionAttachments.values.filter { it.collectionId == collectionId }.sortedBy { it.orderIndex }
        override suspend fun getCollectionAttachmentById(collectionAttachmentId: String): CollectionAttachmentEntity? =
            collectionAttachments[collectionAttachmentId]
        override suspend fun findCollectionAttachmentByObjectId(collectionId: String, objectId: String): CollectionAttachmentEntity? =
            collectionAttachments.values.firstOrNull { it.collectionId == collectionId && it.objectId == objectId }
        override suspend fun findCollectionAttachmentByAttachmentId(collectionId: String, attachmentId: String): CollectionAttachmentEntity? =
            collectionAttachments.values.firstOrNull { it.collectionId == collectionId && it.attachmentId == attachmentId }
        override suspend fun upsertCollectionAttachment(attachment: CollectionAttachmentEntity) {
            collectionAttachments[attachment.collectionAttachmentId] = attachment
        }
        override suspend fun deleteCollectionAttachmentById(collectionAttachmentId: String) {
            collectionAttachments.remove(collectionAttachmentId)
        }
        override suspend fun deleteCollectionAttachmentsForCollection(collectionId: String) {
            collectionAttachments.entries.removeIf { it.value.collectionId == collectionId }
        }
        override fun observeAllCollectionPreviewPages(): Flow<List<CollectionPreviewPageEntity>> =
            MutableStateFlow(collectionPages.values.sortedWith(compareBy({ it.collectionAttachmentId }, { it.pageIndex })))
        override suspend fun getPagesForCollectionAttachment(collectionAttachmentId: String): List<CollectionPreviewPageEntity> =
            collectionPages.values.filter { it.collectionAttachmentId == collectionAttachmentId }.sortedBy { it.pageIndex }
        override suspend fun getPagesForCollection(collectionId: String): List<CollectionPreviewPageEntity> =
            collectionPages.values.filter { it.collectionId == collectionId }.sortedBy { it.pageIndex }
        override suspend fun upsertCollectionPreviewPages(pages: List<CollectionPreviewPageEntity>) {
            pages.forEach { collectionPages[it.pageId] = it }
        }
        override suspend fun deleteCollectionPreviewPageById(pageId: String) { collectionPages.remove(pageId) }
        override suspend fun deleteCollectionPreviewPagesForAttachment(collectionAttachmentId: String) {
            collectionPages.entries.removeIf { it.value.collectionAttachmentId == collectionAttachmentId }
        }
        override suspend fun deleteCollectionPreviewPagesForCollection(collectionId: String) {
            collectionPages.entries.removeIf { it.value.collectionId == collectionId }
        }
        override fun observeReminderConfig(): Flow<CourseReminderConfigEntity?> = MutableStateFlow(reminderConfig)
        override suspend fun getReminderConfig(): CourseReminderConfigEntity? = reminderConfig
        override suspend fun upsertReminderConfig(config: CourseReminderConfigEntity) { reminderConfig = config }
        override suspend fun hasTriggeredReminder(instanceKey: String): Boolean = instanceKey in triggeredReminders
        override suspend fun markReminderTriggered(entry: TriggeredCourseReminderEntity) { triggeredReminders[entry.instanceKey] = entry }
        override suspend fun pruneOldTriggeredReminders(olderThanMillis: Long) {
            triggeredReminders.entries.removeIf { it.value.startTimeMillis < olderThanMillis }
        }
        override suspend fun allScheduledAlarms(): List<ScheduledCourseAlarmEntity> = scheduledAlarms.values.toList()
        override suspend fun upsertScheduledAlarms(alarms: List<ScheduledCourseAlarmEntity>) {
            alarms.forEach { scheduledAlarms[it.instanceKey] = it }
        }
        override suspend fun clearAllScheduledAlarms() { scheduledAlarms.clear() }
        override suspend fun getWidgetState(appWidgetId: Int): ScheduleWidgetStateEntity? = widgetStates[appWidgetId]
        override suspend fun upsertWidgetState(state: ScheduleWidgetStateEntity) { widgetsPut(state) }
        override suspend fun deleteWidgetState(appWidgetId: Int) { widgetStates.remove(appWidgetId) }
        override fun observeCalendarExportEvents(): Flow<List<CalendarExportEventEntity>> =
            MutableStateFlow(calendarExports.values.sortedBy { it.startTimeMillis })
        override suspend fun allCalendarExportEvents(): List<CalendarExportEventEntity> =
            calendarExports.values.sortedBy { it.startTimeMillis }
        override suspend fun getCalendarExportEvent(instanceKey: String): CalendarExportEventEntity? =
            calendarExports[instanceKey]
        override suspend fun upsertCalendarExportEvent(event: CalendarExportEventEntity) {
            calendarExports[event.instanceKey] = event
        }
        override suspend fun upsertCalendarExportEvents(events: List<CalendarExportEventEntity>) {
            events.forEach { calendarExports[it.instanceKey] = it }
        }
        override suspend fun deleteCalendarExportEvent(instanceKey: String) {
            calendarExports.remove(instanceKey)
        }
        override suspend fun clearAllCalendarExportEvents() { calendarExports.clear() }
        private fun widgetsPut(state: ScheduleWidgetStateEntity) { widgetStates[state.appWidgetId] = state }
        override suspend fun clearAllTasks() { tasks.clear() }
        override suspend fun clearAllCourses() { courses.clear() }
        override suspend fun clearAllQuestions() { questions.clear() }
        override suspend fun clearAllAttachments() { attachments.clear() }
    }
}
