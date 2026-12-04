package com.liquidglass.app.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Assignment
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.graphics.vector.ImageVector

enum class AppDestination(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    Schedule(
        title = "课表",
        subtitle = "第 12 周 · 本周课程框架",
        icon = Icons.Rounded.CalendarMonth
    ),
    Homework(
        title = "作业",
        subtitle = "待办任务与进度概览",
        icon = Icons.AutoMirrored.Rounded.Assignment
    ),
    Files(
        title = "文件",
        subtitle = "课程资料与云端空间",
        icon = Icons.Rounded.Folder
    ),
    Settings(
        title = "设置",
        subtitle = "液态玻璃光学与外观配置",
        icon = Icons.Rounded.Settings
    )
}
