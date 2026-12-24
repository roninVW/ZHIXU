package com.zhixu.app.data.schedule

import com.zhixu.app.data.auth.PortalCredentials
import com.zhixu.app.domain.auth.AuthErrorCategory
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.ScheduleSchoolSource
import com.zhixu.app.feature.schedule.model.ScheduleTimeConfigState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Input context passed to a [ScheduleProvider] when syncing remote timetable data.
 * Credentials are ALWAYS supplied by the existing unified WeCom credential pipeline.
 */
data class ScheduleSyncRequest(
    val credentials: PortalCredentials,
    val timeConfig: ScheduleTimeConfigState,
    val monthCount: Int,
    val maxRetries: Int
)

/**
 * Credential pre-check verdict returned by a [ScheduleProvider] before issuing network calls.
 */
data class CredentialValidationIssue(
    val statusMessage: String,
    val errorCategory: AuthErrorCategory,
    val errorDetail: String
)

/**
 * Normalized sync outcome produced by any school's [ScheduleProvider].
 */
sealed class ScheduleProviderOutcome {
    data class Success(
        val courses: List<CourseItem>,
        val rangeLabel: String,
        val succeededMonthKeys: Set<String> = emptySet(),
        val fullRangeSucceeded: Boolean = true,
        val replaceAllForProvider: Boolean = false,
        val partialFailureDetail: String? = null,
        val refreshedCredentials: PortalCredentials? = null
    ) : ScheduleProviderOutcome()

    data class SessionExpired(val reason: String, val statusCode: Int? = null) : ScheduleProviderOutcome()
    data class NetworkError(val reason: String, val isServerError: Boolean = false) : ScheduleProviderOutcome()
    data class ParseError(val reason: String, val detail: String) : ScheduleProviderOutcome()
}

/**
 * Unified abstraction for school-specific schedule fetching & parsing.
 * Different schools implement their own endpoint request & payload mapping while sharing
 * the same encrypted WeCom credential store, [CourseItem] model, local persistence, and UI.
 */
interface ScheduleProvider {
    val source: ScheduleSchoolSource

    fun validateCredentials(credentials: PortalCredentials, nowMillis: Long = System.currentTimeMillis()): CredentialValidationIssue?

    fun syncingStatusMessage(request: ScheduleSyncRequest): String

    suspend fun fetchAndParse(request: ScheduleSyncRequest): ScheduleProviderOutcome
}

/**
 * Existing Campus Portal (校园门户 `portal.example.edu.cn`) schedule provider.
 * Preserves the exact original multi-month fetching and `ZxEventParser` behavior without regression.
 */
class PzhZhixingScheduleProvider(
    private val apiClient: ZxPortalApiClient
) : ScheduleProvider {
    override val source: ScheduleSchoolSource = ScheduleSchoolSource.CAMPUS_PORTAL

    override fun validateCredentials(
        credentials: PortalCredentials,
        nowMillis: Long
    ): CredentialValidationIssue? {
        if (!credentials.hasValidHost) {
            return CredentialValidationIssue(
                statusMessage = "未配置有效的校园门户域名",
                errorCategory = AuthErrorCategory.MissingCredentials,
                errorDetail = "请开启临时 VPN 自动识别校园门户域名，或在「更多设置 / 手动导入」中填写正确的校园门户域名。"
            )
        }
        if (!credentials.hasBearer) {
            return CredentialValidationIssue(
                statusMessage = "缺少 Bearer Token，请重新捕获完整凭据",
                errorCategory = AuthErrorCategory.MissingBearer,
                errorDetail = "校园门户 /api/Sch/GetMyEvents 接口要求携带 Authorization: Bearer 令牌。"
            )
        }
        val meta = credentials.toSafeMetadata(nowMillis)
        if (meta.isLocallyExpired) {
            return CredentialValidationIssue(
                statusMessage = "JWT 授权令牌已过期，请重新在企业微信授权",
                errorCategory = AuthErrorCategory.CredentialsExpired,
                errorDetail = "本地解析令牌过期时间已过，保留现有本地课表。"
            )
        }
        return null
    }

    override fun syncingStatusMessage(request: ScheduleSyncRequest): String {
        val targetMonths = request.monthCount.coerceIn(1, 12)
        val rangeSummary = apiClient.formatRangeSummary(targetMonths)
        return "正在后台同步 $rangeSummary（最近 $targetMonths 个月）课表…"
    }

    override suspend fun fetchAndParse(request: ScheduleSyncRequest): ScheduleProviderOutcome {
        val targetMonths = request.monthCount.coerceIn(1, 12)
        val rangeSummary = apiClient.formatRangeSummary(targetMonths)

        val batchOutcome = withContext(Dispatchers.IO) {
            apiClient.fetchRecentMonthsResilient(
                credentials = request.credentials,
                monthCount = targetMonths,
                perMonthRetries = request.maxRetries.coerceAtMost(2)
            )
        }

        return when (batchOutcome) {
            is PortalBatchFetchOutcome.SessionExpired -> {
                ScheduleProviderOutcome.SessionExpired(batchOutcome.reason, batchOutcome.statusCode)
            }

            is PortalBatchFetchOutcome.BatchResult -> {
                if (batchOutcome.allFailed) {
                    val firstReason = batchOutcome.failedMonths.firstOrNull()?.second ?: "网络请求失败"
                    return ScheduleProviderOutcome.NetworkError(
                        reason = firstReason,
                        isServerError = batchOutcome.hadServerError
                    )
                }

                val parseResult = withContext(Dispatchers.Default) {
                    ZxEventParser.parseMonthPayloadsWithSource(
                        monthPayloads = batchOutcome.succeededMonths,
                        timeConfig = request.timeConfig
                    )
                }
                val parsedCourses = parseResult.getOrElse { parseErr ->
                    return ScheduleProviderOutcome.ParseError(
                        reason = "课表数据解析异常，已保留原有课表",
                        detail = "${parseErr.message ?: "响应结构异常"}（未清空任何本地课程）"
                    )
                }

                if (parsedCourses.isEmpty()) {
                    return ScheduleProviderOutcome.ParseError(
                        reason = "未获取到有效课表数据，已保留原有课表",
                        detail = "所选范围（$rangeSummary）返回课表为空或字段不完整，未清理示例或已有课程。"
                    )
                }

                val succeededKeys = batchOutcome.succeededMonths.map { it.first.key }.toSet()
                val partialDetail = if (batchOutcome.isPartialFailure) {
                    val failedLabels = batchOutcome.failedMonths.joinToString("、") { it.first.displayLabel }
                    "失败月份：$failedLabels；成功月份已更新 ${parsedCourses.size} 条事件，原有数据未丢失。"
                } else {
                    null
                }

                ScheduleProviderOutcome.Success(
                    courses = parsedCourses,
                    rangeLabel = rangeSummary,
                    succeededMonthKeys = succeededKeys,
                    fullRangeSucceeded = batchOutcome.allSucceeded,
                    replaceAllForProvider = false,
                    partialFailureDetail = partialDetail,
                    refreshedCredentials = batchOutcome.refreshedCredentials
                )
            }
        }
    }
}
