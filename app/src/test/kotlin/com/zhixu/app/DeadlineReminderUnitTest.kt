package com.zhixu.app

import com.zhixu.app.data.homework.HomeworkTask
import com.zhixu.app.data.homework.Subject
import com.zhixu.app.data.homework.TaskStatus
import com.zhixu.app.data.homework.TaskType
import com.zhixu.app.data.homework.reminder.DeadlineReminderConfig
import com.zhixu.app.data.homework.reminder.DeadlineReminderPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeadlineReminderUnitTest {

    private val baseNow = 1_760_000_000_000L

    private fun makeTask(
        key: String,
        type: TaskType = TaskType.WORK,
        status: TaskStatus = TaskStatus.TODO,
        dueOffsetMin: Long? = 120L,
        demo: Boolean = false
    ): HomeworkTask = HomeworkTask(
        key = key,
        courseId = "c1",
        courseName = "操作系统原理",
        clazzId = "cls1",
        subject = Subject.CS,
        type = type,
        title = "测试任务 $key",
        status = status,
        statusText = status.label,
        dueAt = dueOffsetMin?.let { baseNow + it * 60_000L },
        isPreviewDemo = demo
    )

    @Test
    fun planReminders_respectsMasterAndCategorySwitches() {
        val work = makeTask("WORK|c1|#1", type = TaskType.WORK, dueOffsetMin = 180L)
        val exam = makeTask("EXAM|c1|#2", type = TaskType.EXAM, dueOffsetMin = 180L)
        val tasks = listOf(work, exam)

        // Master OFF -> schedules nothing
        val offPlan = DeadlineReminderPolicy.planReminders(
            tasks = tasks,
            config = DeadlineReminderConfig(enabled = false, homeworkEnabled = true, examEnabled = true),
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertTrue(offPlan.toSchedule.isEmpty())
        assertTrue(offPlan.toNotifyImmediately.isEmpty())

        // Homework ON, Exam OFF -> schedules only work
        val hwOnly = DeadlineReminderPolicy.planReminders(
            tasks = tasks,
            config = DeadlineReminderConfig(enabled = true, homeworkEnabled = true, examEnabled = false, homeworkLeadMinutes = 60),
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertEquals(listOf("WORK|c1|#1"), hwOnly.toSchedule.map { it.task.key })

        // Homework OFF, Exam ON -> schedules only exam with exam lead time
        val examOnly = DeadlineReminderPolicy.planReminders(
            tasks = tasks,
            config = DeadlineReminderConfig(enabled = true, homeworkEnabled = false, examEnabled = true, examLeadMinutes = 45),
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertEquals(listOf("EXAM|c1|#2"), examOnly.toSchedule.map { it.task.key })
        assertEquals(exam.dueAt!! - 45L * 60_000L, examOnly.toSchedule[0].triggerAtMillis)
    }

    @Test
    fun planReminders_filtersCompletedExpiredNoDeadlineAndDemoTasks() {
        val tasks = listOf(
            makeTask("WORK|c1|#todo", status = TaskStatus.TODO, dueOffsetMin = 180L),
            makeTask("WORK|c1|#submitted", status = TaskStatus.SUBMITTED, dueOffsetMin = 180L),
            makeTask("WORK|c1|#graded", status = TaskStatus.GRADED, dueOffsetMin = 180L),
            makeTask("WORK|c1|#expired_status", status = TaskStatus.EXPIRED, dueOffsetMin = 180L),
            makeTask("WORK|c1|#past_due", status = TaskStatus.TODO, dueOffsetMin = -5L),
            makeTask("WORK|c1|#due_now", status = TaskStatus.TODO, dueOffsetMin = 0L),
            makeTask("WORK|c1|#no_due", status = TaskStatus.TODO, dueOffsetMin = null),
            makeTask("WORK|c1|#demo", status = TaskStatus.TODO, dueOffsetMin = 180L, demo = true)
        )

        val plan = DeadlineReminderPolicy.planReminders(
            tasks = tasks,
            config = DeadlineReminderConfig(enabled = true, homeworkLeadMinutes = 60),
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertEquals(listOf("WORK|c1|#todo"), plan.toSchedule.map { it.task.key })
        assertTrue("Past-due tasks must NEVER trigger immediate notifications", plan.toNotifyImmediately.isEmpty())
    }

    @Test
    fun planReminders_handlesImminentDeadlineBoundaryAndDeduplication() {
        val imminent = makeTask("WORK|c1|#imminent", dueOffsetMin = 25L) // < 60m lead, still unfinished
        val pastDue = makeTask("WORK|c1|#past", dueOffsetMin = -1L)
        val future = makeTask("WORK|c1|#future", dueOffsetMin = 120L)
        val cfg = DeadlineReminderConfig(enabled = true, homeworkLeadMinutes = 60)

        // First evaluation: imminent triggers immediately once; future is scheduled; pastDue ignored
        val first = DeadlineReminderPolicy.planReminders(
            tasks = listOf(imminent, pastDue, future),
            config = cfg,
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertEquals(listOf("WORK|c1|#imminent"), first.toNotifyImmediately.map { it.task.key })
        assertEquals(listOf("WORK|c1|#future"), first.toSchedule.map { it.task.key })

        // Re-evaluation after imminent fingerprint recorded -> zero duplicates
        val sentFp = setOf(first.toNotifyImmediately[0].fingerprint)
        val second = DeadlineReminderPolicy.planReminders(
            tasks = listOf(imminent, pastDue, future),
            config = cfg,
            nowMillis = baseNow + 60_000L,
            sentFingerprints = sentFp
        )
        assertTrue(second.toNotifyImmediately.isEmpty())
        assertEquals(listOf("WORK|c1|#future"), second.toSchedule.map { it.task.key })

        // If teacher extends deadline -> new fingerprint -> rescheduled cleanly!
        val extended = imminent.copy(dueAt = baseNow + 240L * 60_000L)
        val afterExtend = DeadlineReminderPolicy.planReminders(
            tasks = listOf(extended),
            config = cfg,
            nowMillis = baseNow,
            sentFingerprints = sentFp
        )
        assertEquals(listOf("WORK|c1|#imminent"), afterExtend.toSchedule.map { it.task.key })
        assertNotEquals(first.toNotifyImmediately[0].fingerprint, afterExtend.toSchedule[0].fingerprint)

        // If user changes leadMinutes from 60 -> 15 -> new fingerprint -> rescheduled cleanly!
        val changedLead = DeadlineReminderPolicy.planReminders(
            tasks = listOf(imminent),
            config = cfg.copy(homeworkLeadMinutes = 15),
            nowMillis = baseNow,
            sentFingerprints = sentFp
        )
        assertEquals(listOf("WORK|c1|#imminent"), changedLead.toSchedule.map { it.task.key })
        assertEquals(imminent.dueAt!! - 15L * 60_000L, changedLead.toSchedule[0].triggerAtMillis)
    }

    @Test
    fun fireTimeEligibility_rejectsCompletedDeletedRescheduledOrDisabledTasks() {
        val task = makeTask("EXAM|c1|#midterm", type = TaskType.EXAM, dueOffsetMin = 30L)
        val dueAt = task.dueAt!!
        val cfg = DeadlineReminderConfig(enabled = true, examEnabled = true, examLeadMinutes = 30)

        assertTrue(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task,
                config = cfg,
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Completed task -> blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task.copy(status = TaskStatus.SUBMITTED),
                config = cfg,
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Deleted task -> blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = null,
                config = cfg,
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Deadline changed -> stale alarm blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task.copy(dueAt = dueAt + 3_600_000L),
                config = cfg,
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Lead time changed -> stale alarm blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task,
                config = cfg.copy(examLeadMinutes = 60),
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Category turned off -> blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task,
                config = cfg.copy(examEnabled = false),
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = baseNow
            )
        )
        // Already past deadline -> blocked
        assertFalse(
            DeadlineReminderPolicy.isEligibleAtFireTime(
                liveTask = task,
                config = cfg,
                expectedDueAtMillis = dueAt,
                expectedLeadMinutes = 30,
                nowMillis = dueAt + 1_000L
            )
        )
    }

    @Test
    fun simultaneousTasks_getDistinctIdsInDisjointRangeAndCleanDurationFormatting() {
        val t1 = makeTask("WORK|c1|#a", dueOffsetMin = 120L)
        val t2 = makeTask("EXAM|c1|#b", type = TaskType.EXAM, dueOffsetMin = 120L)
        val plan = DeadlineReminderPolicy.planReminders(
            tasks = listOf(t1, t2),
            config = DeadlineReminderConfig(enabled = true, homeworkLeadMinutes = 60, examLeadMinutes = 60),
            nowMillis = baseNow,
            sentFingerprints = emptySet()
        )
        assertEquals(2, plan.toSchedule.size)
        val p1 = plan.toSchedule[0]
        val p2 = plan.toSchedule[1]
        assertNotEquals(p1.requestCode, p2.requestCode)
        assertNotEquals(p1.notificationId, p2.notificationId)
        assertTrue(p1.notificationId in 700_000..1_199_999)
        assertTrue(p2.notificationId in 700_000..1_199_999)

        assertEquals("30分钟", DeadlineReminderPolicy.formatLeadDuration(30))
        assertEquals("1小时", DeadlineReminderPolicy.formatLeadDuration(60))
        assertEquals("1小时30分钟", DeadlineReminderPolicy.formatLeadDuration(90))
        assertEquals("1天", DeadlineReminderPolicy.formatLeadDuration(1440))
        assertEquals("不足 1 分钟", DeadlineReminderPolicy.formatRemainingTime(20_000L))
        assertEquals("2小时15分钟", DeadlineReminderPolicy.formatRemainingTime((2 * 60 + 15) * 60_000L))
    }
}
