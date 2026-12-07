package com.zhixu.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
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

    private fun handleDeepLinkIntent(intent: Intent?) {
        if (intent == null) return
        val dest = intent.getStringExtra(EXTRA_OPEN_DESTINATION)?.trim()
        val courseId = intent.getStringExtra(EXTRA_OPEN_COURSE_ID)?.trim()?.takeIf { it.isNotEmpty() }
        val taskKey = intent.getStringExtra(EXTRA_OPEN_TASK_KEY)?.trim()?.takeIf { it.isNotEmpty() }
        when {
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
        const val EXTRA_OPEN_DESTINATION = "extra_open_destination"
        const val DESTINATION_SCHEDULE = "schedule"
        const val DESTINATION_HOMEWORK = "homework"
        const val EXTRA_OPEN_COURSE_ID = "extra_open_course_id"
        const val EXTRA_OPEN_TASK_KEY = "extra_open_task_key"
    }
}
