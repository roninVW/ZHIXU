package com.zhixu.app

import com.zhixu.app.data.homework.AttachmentDownloadOutcome
import com.zhixu.app.data.homework.AttachmentFileType
import com.zhixu.app.data.homework.AttachmentResolveResult
import com.zhixu.app.data.homework.ChaoxingAttachmentResolver
import com.zhixu.app.data.homework.ChaoxingCourse
import com.zhixu.app.data.homework.ChaoxingCourseEntity
import com.zhixu.app.data.homework.ChaoxingDetailParser
import com.zhixu.app.data.homework.ChaoxingHttp
import com.zhixu.app.data.homework.ChaoxingParsers
import com.zhixu.app.data.homework.ChaoxingSource
import com.zhixu.app.data.homework.HomeworkAttachment
import com.zhixu.app.data.homework.HomeworkAttachmentDownloader
import com.zhixu.app.data.homework.HomeworkAttachmentEntity
import com.zhixu.app.data.homework.HomeworkDao
import com.zhixu.app.data.homework.HomeworkQuestionEntity
import com.zhixu.app.data.homework.HomeworkSyncEngine
import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.HomeworkTaskEntity
import com.zhixu.app.data.homework.LocalFileEntity
import com.zhixu.app.data.homework.QuestionType
import com.zhixu.app.data.homework.StatusHistoryEntity
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.SubjectClassifier
import com.zhixu.app.data.homework.TaskBuckets
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.toDomain
import com.zhixu.app.data.homework.toEntity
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

    /** Lightweight in-memory [HomeworkDao] for fast deterministic JVM sync & download tests. */
    private class InMemoryHomeworkDao : HomeworkDao {
        private val courses = LinkedHashMap<String, ChaoxingCourseEntity>()
        private val tasks = LinkedHashMap<String, HomeworkTaskEntity>()
        private val history = mutableListOf<StatusHistoryEntity>()
        private val questions = LinkedHashMap<Pair<String, Int>, HomeworkQuestionEntity>()
        private val attachments = LinkedHashMap<Pair<String, String>, HomeworkAttachmentEntity>()
        private val localFiles = LinkedHashMap<String, LocalFileEntity>()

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
        override suspend fun findLocalFileByAttachmentId(attachmentId: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.attachmentId == attachmentId }
        override suspend fun findLocalFileBySha256(sha256: String): LocalFileEntity? =
            localFiles.values.firstOrNull { it.sha256 == sha256 }
        override suspend fun upsertLocalFile(entity: LocalFileEntity) { localFiles[entity.localFileId] = entity }
        override suspend fun deleteLocalFileById(localFileId: String) { localFiles.remove(localFileId) }
        override suspend fun clearAllTasks() { tasks.clear() }
        override suspend fun clearAllCourses() { courses.clear() }
        override suspend fun clearAllQuestions() { questions.clear() }
        override suspend fun clearAllAttachments() { attachments.clear() }
    }
}
