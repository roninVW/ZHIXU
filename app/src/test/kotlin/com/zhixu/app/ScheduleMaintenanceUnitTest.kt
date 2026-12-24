package com.zhixu.app

import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.data.schedule.ZxPortalApiClient
import com.zhixu.app.data.schedule.maintenance.CredentialHealthState
import com.zhixu.app.data.schedule.maintenance.MaintenanceTrigger
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceConfig
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenancePolicy
import com.zhixu.app.data.schedule.maintenance.SyncOutcomeCategory
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ScheduleMaintenanceUnitTest {

    private fun buildJwtWithExpSeconds(expEpochSeconds: Long): String {
        val header = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
        val payload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"tester","exp":$expEpochSeconds}""".toByteArray(Charsets.UTF_8))
        return "$header.$payload.signaturePlaceholder"
    }

    @Test
    fun classifyHttpStatus_separatesAuthExpiryFromServerAndNetworkFailures() {
        assertEquals(SyncOutcomeCategory.CREDENTIAL_EXPIRED, ScheduleMaintenancePolicy.classifyHttpStatus(401))
        assertEquals(SyncOutcomeCategory.CREDENTIAL_EXPIRED, ScheduleMaintenancePolicy.classifyHttpStatus(403))
        assertEquals(SyncOutcomeCategory.CREDENTIAL_EXPIRED, ScheduleMaintenancePolicy.classifyHttpStatus(302))
        assertEquals(SyncOutcomeCategory.SERVER_ERROR, ScheduleMaintenancePolicy.classifyHttpStatus(500))
        assertEquals(SyncOutcomeCategory.SERVER_ERROR, ScheduleMaintenancePolicy.classifyHttpStatus(503))
        assertEquals(SyncOutcomeCategory.NETWORK_ERROR, ScheduleMaintenancePolicy.classifyHttpStatus(null))
    }

    @Test
    fun evaluateCredentialHealth_detectsValidExpiringSoonExpiredFailedAndUnknown() {
        val nowMs = 1_750_000_000_000L
        val validToken = buildJwtWithExpSeconds((nowMs + 24L * 3600_000L) / 1000L)
        val expiringSoonToken = buildJwtWithExpSeconds((nowMs + 2L * 3600_000L) / 1000L)
        val expiredToken = buildJwtWithExpSeconds((nowMs - 60_000L) / 1000L)

        val validCred = PortalCredentials(
            cookieHeader = ".ASPXAUTH=abc",
            bearerToken = validToken,
            host = "campus.test.internal"
        )
        assertEquals(
            CredentialHealthState.VALID,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                portalCredentials = validCred,
                hasChaoxingCookie = false,
                confirmedExpired = false,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )

        val soonCred = validCred.copy(bearerToken = expiringSoonToken)
        assertEquals(
            CredentialHealthState.EXPIRING_SOON,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                portalCredentials = soonCred,
                hasChaoxingCookie = false,
                confirmedExpired = false,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )

        val expiredCred = validCred.copy(bearerToken = expiredToken)
        assertEquals(
            CredentialHealthState.EXPIRED,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                portalCredentials = expiredCred,
                hasChaoxingCookie = false,
                confirmedExpired = false,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )

        // Network/server verification error does NOT mark valid token as expired
        assertEquals(
            CredentialHealthState.VERIFY_FAILED,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                portalCredentials = validCred,
                hasChaoxingCookie = false,
                confirmedExpired = false,
                lastVerifyFailed = true,
                nowMillis = nowMs
            )
        )

        // Missing credentials -> UNKNOWN
        assertEquals(
            CredentialHealthState.UNKNOWN,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CAMPUS_PORTAL,
                portalCredentials = null,
                hasChaoxingCookie = false,
                confirmedExpired = false,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )

        // Chaoxing source states
        assertEquals(
            CredentialHealthState.VALID,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CHAOXING_KB,
                portalCredentials = null,
                hasChaoxingCookie = true,
                confirmedExpired = false,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )
        assertEquals(
            CredentialHealthState.EXPIRED,
            ScheduleMaintenancePolicy.evaluateCredentialHealth(
                source = ScheduleSchoolSource.CHAOXING_KB,
                portalCredentials = null,
                hasChaoxingCookie = true,
                confirmedExpired = true,
                lastVerifyFailed = false,
                nowMillis = nowMs
            )
        )
    }

    @Test
    fun mergeRenewedCredentials_updatesRotatedCookiesAndTokenAndIgnoresNoOps() {
        val base = PortalCredentials(
            cookieHeader = ".ASPXAUTH=oldAuth; ASP.NET_SessionId=sess1",
            bearerToken = "old_token_value_1234567890",
            host = "campus.test.internal"
        )

        // Unchanged headers return null (no redundant write)
        assertNull(
            ZxPortalApiClient.mergeRenewedCredentials(
                current = base,
                setCookieHeaders = listOf(".ASPXAUTH=oldAuth; Path=/; HttpOnly"),
                rotatedAuthHeader = ""
            )
        )

        // Updated cookie + rotated bearer token are merged while preserving existing session cookie
        val renewed = ZxPortalApiClient.mergeRenewedCredentials(
            current = base,
            setCookieHeaders = listOf(".ASPXAUTH=freshAuth999; Path=/; HttpOnly"),
            rotatedAuthHeader = "Bearer new_rotated_token_abcdefghijk"
        )
        assertNotNull(renewed)
        assertTrue(renewed!!.cookieHeader.contains(".ASPXAUTH=freshAuth999"))
        assertTrue(renewed.cookieHeader.contains("ASP.NET_SessionId=sess1"))
        assertEquals("new_rotated_token_abcdefghijk", renewed.bearerToken)
    }

    @Test
    fun computeCoursesFingerprint_isOrderIndependentAndDetectsRealChanges() {
        val c1 = CourseItem(
            id = "c1",
            title = "高等数学",
            location = "A101",
            teacher = "张老师",
            dayOfWeek = 1,
            startMinute = 480,
            endMinute = 580,
            source = CourseSource.SYNCED,
            remoteId = "r1"
        )
        val c2 = CourseItem(
            id = "c2",
            title = "数据结构",
            location = "B202",
            teacher = "李老师",
            dayOfWeek = 3,
            startMinute = 600,
            endMinute = 700,
            source = CourseSource.SYNCED,
            remoteId = "r2"
        )

        val fpA = ScheduleMaintenancePolicy.computeCoursesFingerprint(listOf(c1, c2))
        val fpB = ScheduleMaintenancePolicy.computeCoursesFingerprint(listOf(c2, c1))
        assertEquals(fpA, fpB)

        val fpChanged = ScheduleMaintenancePolicy.computeCoursesFingerprint(
            listOf(c1, c2.copy(location = "B305"))
        )
        assertNotEquals(fpA, fpChanged)
    }

    @Test
    fun deduplicationCoalescingAndRetryPolicies_behaveSafely() {
        val now = 1_750_000_000_000L

        // Expiry notification deduplication
        assertTrue(ScheduleMaintenancePolicy.shouldSendExpiryNotification(0L, now))
        assertFalse(ScheduleMaintenancePolicy.shouldSendExpiryNotification(now - 60_000L, now))
        assertTrue(
            ScheduleMaintenancePolicy.shouldSendExpiryNotification(
                now - ScheduleMaintenancePolicy.EXPIRY_NOTIFICATION_COOLDOWN_MS - 1L,
                now
            )
        )

        // Duplicate trigger coalescing
        assertTrue(ScheduleMaintenancePolicy.shouldCoalesceTrigger(MaintenanceTrigger.PERIODIC_WORKER, now - 10_000L, now))
        assertTrue(ScheduleMaintenancePolicy.shouldCoalesceTrigger(MaintenanceTrigger.STARTUP_CHECK, now - 30_000L, now))
        assertFalse(ScheduleMaintenancePolicy.shouldCoalesceTrigger(MaintenanceTrigger.IMMEDIATE_MANUAL, now - 5_000L, now))
        assertFalse(ScheduleMaintenancePolicy.shouldCoalesceTrigger(MaintenanceTrigger.POST_CREDENTIAL_RECOVERY, now - 5_000L, now))
        assertFalse(ScheduleMaintenancePolicy.shouldCoalesceTrigger(MaintenanceTrigger.PERIODIC_WORKER, now - 120_000L, now))

        // Bounded WorkManager retries
        assertTrue(ScheduleMaintenancePolicy.shouldWorkerRetry(SyncOutcomeCategory.NETWORK_ERROR, runAttemptCount = 0))
        assertTrue(ScheduleMaintenancePolicy.shouldWorkerRetry(SyncOutcomeCategory.SERVER_ERROR, runAttemptCount = 1))
        assertFalse(ScheduleMaintenancePolicy.shouldWorkerRetry(SyncOutcomeCategory.NETWORK_ERROR, runAttemptCount = 2))
        assertFalse(ScheduleMaintenancePolicy.shouldWorkerRetry(SyncOutcomeCategory.CREDENTIAL_EXPIRED, runAttemptCount = 0))
        assertFalse(ScheduleMaintenancePolicy.shouldWorkerRetry(SyncOutcomeCategory.UNAUTHORIZED, runAttemptCount = 0))

        // Default interval is 3 hours and clamps safely
        assertEquals(3, ScheduleMaintenanceConfig().effectiveIntervalHours)
        assertEquals(1, ScheduleMaintenanceConfig(intervalHours = 0).effectiveIntervalHours)
        assertEquals(24, ScheduleMaintenanceConfig(intervalHours = 99).effectiveIntervalHours)
    }
}
