package com.liquidglass.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.ViewModelProvider
import com.liquidglass.app.core.rememberAppState
import com.liquidglass.app.feature.hitokoto.HitokotoViewModel
import com.liquidglass.app.feature.homework.HomeworkViewModel
import com.liquidglass.app.feature.schedule.sync.ScheduleSyncViewModel
import com.liquidglass.app.feature.update.UpdateViewModel
import com.liquidglass.app.navigation.LiquidGlassScaffold

class MainActivity : ComponentActivity() {
    private lateinit var updateViewModel: UpdateViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val syncViewModel = ViewModelProvider(this)[ScheduleSyncViewModel::class.java]
        val homeworkViewModel = ViewModelProvider(this)[HomeworkViewModel::class.java]
        val hitokotoViewModel = ViewModelProvider(this)[HitokotoViewModel::class.java]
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
        if (::updateViewModel.isInitialized) {
            updateViewModel.onAppResumed(this)
        }
    }
}
