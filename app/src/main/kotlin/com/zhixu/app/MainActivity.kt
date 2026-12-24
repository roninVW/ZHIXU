package com.zhixu.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import com.zhixu.app.core.rememberAppState
import com.zhixu.app.feature.hitokoto.HitokotoViewModel
import com.zhixu.app.feature.homework.HomeworkViewModel
import com.zhixu.app.feature.schedule.sync.ScheduleSyncViewModel
import com.zhixu.app.feature.update.UpdateViewModel
import com.zhixu.app.navigation.LiquidGlassScaffold
import kotlinx.coroutines.flow.MutableStateFlow

data class ScheduleDeepLink(
    val destination: String,
    val courseId: String?,
    val taskKey: String? = null,
    val authSourceId: String? = null,
    val token: Long = System.nanoTime()
)

class MainActivity : ComponentActivity() {
    private lateinit var syncViewModel: ScheduleSyncViewModel
    private lateinit var updateViewModel: UpdateViewModel
    private lateinit var hitokotoViewModel: HitokotoViewModel
    private val pendingDeepLink = MutableStateFlow<ScheduleDeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        configureAdaptiveRefreshRate()

        syncViewModel = ViewModelProvider(this)[ScheduleSyncViewModel::class.java]
        val homeworkViewModel = ViewModelProvider(this)[HomeworkViewModel::class.java]
        hitokotoViewModel = ViewModelProvider(this)[HitokotoViewModel::class.java]
        updateViewModel = ViewModelProvider(this)[UpdateViewModel::class.java]
        handleDeepLinkIntent(intent)

        setContent {
            val systemDark = isSystemInDarkTheme()
            val appState = rememberAppState(initialDarkTheme = systemDark)
            val deepLink by pendingDeepLink.collectAsState()

            LaunchedEffect(appState.isDarkTheme) {
                val style = if (appState.isDarkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            LiquidGlassScaffold(
                appState = appState,
                syncViewModel = syncViewModel,
                homeworkViewModel = homeworkViewModel,
                hitokotoViewModel = hitokotoViewModel,
                updateViewModel = updateViewModel,
                pendingDeepLink = deepLink,
                onConsumeDeepLink = { pendingDeepLink.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    /**
     * Opts into the display's native high refresh rate (e.g. 90Hz/120Hz) ONLY when supported by
     * the hardware at the current physical resolution; leaves 60Hz devices untouched.
     */
    private fun configureAdaptiveRefreshRate() {
        runCatching {
            val activeDisplay: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display
            } else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            } ?: return
            val currentMode = activeDisplay.mode ?: return
            val candidates = activeDisplay.supportedModes.map { mode ->
                DisplayRefreshMode(
                    modeId = mode.modeId,
                    physicalWidth = mode.physicalWidth,
                    physicalHeight = mode.physicalHeight,
                    refreshRateHz = mode.refreshRate
                )
            }
            val preferred = DisplayRefreshRatePolicy.selectPreferredMode(
                modes = candidates,
                currentWidth = currentMode.physicalWidth,
                currentHeight = currentMode.physicalHeight,
                currentRefreshRateHz = currentMode.refreshRate
            ) ?: return
            val lp: WindowManager.LayoutParams = window.attributes
            if (lp.preferredDisplayModeId != preferred.modeId) {
                lp.preferredDisplayModeId = preferred.modeId
                lp.preferredRefreshRate = preferred.refreshRateHz
                window.attributes = lp
            }
        }
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        if (intent == null) return
        val dest = intent.getStringExtra(EXTRA_OPEN_DESTINATION)?.trim()
        val courseId = intent.getStringExtra(EXTRA_OPEN_COURSE_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val taskKey = intent.getStringExtra(EXTRA_OPEN_TASK_KEY)?.trim()?.takeIf { it.isNotEmpty() }
        val authSourceId = intent.getStringExtra(EXTRA_AUTH_SOURCE_ID)?.trim()?.takeIf { it.isNotEmpty() }
        when {
            dest == DESTINATION_SCHEDULE_AUTH || intent.action == ACTION_OPEN_SCHEDULE_AUTH_DEEP_LINK -> {
                pendingDeepLink.value = ScheduleDeepLink(
                    destination = DESTINATION_SCHEDULE_AUTH,
                    courseId = null,
                    taskKey = null,
                    authSourceId = authSourceId
                )
            }
            dest == DESTINATION_VPN_CAPTURE_SUCCESS || intent.action == ACTION_OPEN_VPN_CAPTURE_SUCCESS_DEEP_LINK -> {
                pendingDeepLink.value = ScheduleDeepLink(
                    destination = DESTINATION_VPN_CAPTURE_SUCCESS,
                    courseId = null,
                    taskKey = null
                )
            }
            dest == DESTINATION_HOMEWORK || taskKey != null -> {
                pendingDeepLink.value = ScheduleDeepLink(
                    destination = DESTINATION_HOMEWORK,
                    courseId = null,
                    taskKey = taskKey
                )
            }
            dest == DESTINATION_SCHEDULE || courseId != null -> {
                pendingDeepLink.value = ScheduleDeepLink(
                    destination = DESTINATION_SCHEDULE,
                    courseId = courseId,
                    taskKey = null
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::syncViewModel.isInitialized) {
            syncViewModel.refreshChaoxingLoginStatus()
        }
        if (::updateViewModel.isInitialized) {
            updateViewModel.onAppResumed(this)
        }
        if (::hitokotoViewModel.isInitialized) {
            hitokotoViewModel.setAppForeground(true)
        }
    }

    override fun onPause() {
        if (::hitokotoViewModel.isInitialized) {
            hitokotoViewModel.setAppForeground(false)
        }
        super.onPause()
    }

    companion object {
        const val ACTION_OPEN_SCHEDULE_DEEP_LINK = "com.zhixu.app.action.OPEN_SCHEDULE_DEEP_LINK"
        const val ACTION_OPEN_HOMEWORK_DEEP_LINK = "com.zhixu.app.action.OPEN_HOMEWORK_DEEP_LINK"
        const val ACTION_OPEN_SCHEDULE_AUTH_DEEP_LINK = "com.zhixu.app.action.OPEN_SCHEDULE_AUTH_DEEP_LINK"
        const val ACTION_OPEN_VPN_CAPTURE_SUCCESS_DEEP_LINK = "com.zhixu.app.action.OPEN_VPN_CAPTURE_SUCCESS_DEEP_LINK"
        const val EXTRA_OPEN_DESTINATION = "extra_open_destination"
        const val DESTINATION_SCHEDULE = "schedule"
        const val DESTINATION_HOMEWORK = "homework"
        const val DESTINATION_SCHEDULE_AUTH = "schedule_auth"
        const val DESTINATION_VPN_CAPTURE_SUCCESS = "vpn_capture_success"
        const val EXTRA_OPEN_COURSE_ID = "extra_open_course_id"
        const val EXTRA_OPEN_TASK_KEY = "extra_open_task_key"
        const val EXTRA_AUTH_SOURCE_ID = "extra_auth_source_id"
    }
}

data class DisplayRefreshMode(
    val modeId: Int,
    val physicalWidth: Int,
    val physicalHeight: Int,
    val refreshRateHz: Float
)

/**
 * Pure refresh-rate mode selector: picks the highest refresh mode matching the current physical
 * resolution up to 120Hz (never forcing high refresh on 60Hz displays and never altering resolution).
 */
object DisplayRefreshRatePolicy {
    const val TARGET_MAX_REFRESH_HZ: Float = 120.5f

    fun selectPreferredMode(
        modes: List<DisplayRefreshMode>,
        currentWidth: Int,
        currentHeight: Int,
        currentRefreshRateHz: Float
    ): DisplayRefreshMode? {
        val sameRes = modes.filter {
            it.physicalWidth == currentWidth &&
                it.physicalHeight == currentHeight &&
                it.refreshRateHz <= TARGET_MAX_REFRESH_HZ
        }
        val best = sameRes.maxByOrNull { it.refreshRateHz } ?: return null
        return if (best.refreshRateHz > currentRefreshRateHz + 1f && best.refreshRateHz >= 89f) {
            best
        } else {
            null
        }
    }
}
