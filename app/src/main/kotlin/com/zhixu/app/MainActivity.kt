package com.zhixu.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.ViewModelProvider
import com.zhixu.app.core.rememberAppState
import com.zhixu.app.feature.hitokoto.HitokotoViewModel
import com.zhixu.app.feature.homework.HomeworkViewModel
import com.zhixu.app.feature.schedule.sync.ScheduleSyncViewModel
import com.zhixu.app.feature.update.UpdateViewModel
import com.zhixu.app.navigation.LiquidGlassScaffold

class MainActivity : ComponentActivity() {
    private lateinit var syncViewModel: ScheduleSyncViewModel
    private lateinit var updateViewModel: UpdateViewModel
    private lateinit var hitokotoViewModel: HitokotoViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        syncViewModel = ViewModelProvider(this)[ScheduleSyncViewModel::class.java]
        val homeworkViewModel = ViewModelProvider(this)[HomeworkViewModel::class.java]
        hitokotoViewModel = ViewModelProvider(this)[HitokotoViewModel::class.java]
        updateViewModel = ViewModelProvider(this)[UpdateViewModel::class.java]

        setContent {
            val systemDark = isSystemInDarkTheme()
            val appState = rememberAppState(initialDarkTheme = systemDark)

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
                updateViewModel = updateViewModel
            )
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
}
