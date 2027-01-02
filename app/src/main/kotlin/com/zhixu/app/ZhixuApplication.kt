package com.zhixu.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.zhixu.app.data.homework.reminder.DeadlineReminderScheduler
import com.zhixu.app.data.homework.reminder.DeadlineReminderStore
import com.zhixu.app.data.schedule.maintenance.ScheduleMaintenanceScheduler
import com.zhixu.app.feature.hitokoto.HitokotoTypography
import com.zhixu.app.feature.homework.geometric.HomeworkCardStyleStore
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetRefreshCoordinator
import com.zhixu.app.feature.schedule.widget.WidgetRefreshReason
import com.zhixu.app.ui.adaptive.AppUiThemeStore
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight, leak-free process foreground state tracker (holds zero Activity references).
 */
object AppForegroundTracker {
    @Volatile
    var isForeground: Boolean = false
        internal set
}

/**
 * Standard Android Application entry point:
 * - Restores desktop widget runtime triggers & timeline transition alarms whenever the process
 *   starts (including cold start after system process reclamation).
 * - Tracks app foreground/background transitions so exiting back to the home screen triggers a
 *   fresh, debounced widget refresh from local storage without any network calls.
 */
class ZhixuApplication : Application() {

    private val startedActivityCount = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        val appContext = applicationContext

        // Preload bundled Noto Serif SC font off the main thread for instant Hitokoto serif rendering
        HitokotoTypography.preloadAsync(appContext)
        AppUiThemeStore.ensureInitialized(appContext)
        HomeworkCardStyleStore.ensureInitialized(appContext)
        if (DeadlineReminderStore.ensureLoaded(appContext).enabled) {
            DeadlineReminderScheduler.rescheduleAsync(appContext)
        }

        // Ensure WorkManager periodic schedule sync & credential maintenance matches persisted config
        ScheduleMaintenanceScheduler.ensureScheduled(appContext)

        // Recover widget triggers, background JobScheduler sweeps & fresh transition alarm if any widgets exist
        if (ScheduleWidgetRefreshCoordinator.hasAnyActiveWidgets(appContext)) {
            ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
            ScheduleWidgetRefreshCoordinator.ensureBackgroundJobsScheduled(appContext)
            ScheduleWidgetRefreshCoordinator.requestRefreshAsync(
                context = appContext,
                reason = WidgetRefreshReason.PROCESS_START,
                force = false
            )
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

            override fun onActivityStarted(activity: Activity) {
                val count = startedActivityCount.incrementAndGet()
                AppForegroundTracker.isForeground = count > 0
                if (count == 1 && ScheduleWidgetRefreshCoordinator.hasAnyActiveWidgets(appContext)) {
                    ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
                    ScheduleWidgetRefreshCoordinator.requestRefreshAsync(
                        context = appContext,
                        reason = WidgetRefreshReason.APP_FOREGROUNDED,
                        force = false
                    )
                }
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                val remaining = startedActivityCount.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0 && !activity.isChangingConfigurations) {
                    AppForegroundTracker.isForeground = false
                    if (ScheduleWidgetRefreshCoordinator.hasAnyActiveWidgets(appContext)) {
                        ScheduleWidgetRefreshCoordinator.ensureRuntimeTriggersRegistered(appContext)
                        ScheduleWidgetRefreshCoordinator.requestRefreshAsync(
                            context = appContext,
                            reason = WidgetRefreshReason.APP_BACKGROUNDED,
                            force = false
                        )
                    }
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
