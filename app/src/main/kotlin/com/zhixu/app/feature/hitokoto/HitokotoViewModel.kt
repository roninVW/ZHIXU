package com.zhixu.app.feature.hitokoto

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zhixu.app.data.hitokoto.HitokotoFetchResult
import com.zhixu.app.data.hitokoto.HitokotoQuote
import com.zhixu.app.data.hitokoto.HitokotoRepository
import com.zhixu.app.data.hitokoto.HitokotoSettings
import com.zhixu.app.data.hitokoto.HitokotoSettingsStore
import com.zhixu.app.data.hitokoto.HitokotoTransitionStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/**
 * Explicit quote switch lifecycle preventing duplicate enter/exit animations:
 *
 * `Visible` -> (user click / auto-refresh) -> `Exiting` (play old quote sink/blur/fade)
 * -> (exit finished) -> `Loading` (old quote 100% invisible; fetch fresh quote on IO)
 * -> (fetch resolved) -> `Entering` (commit new quote + author once; play single emerge)
 * -> (enter finished) -> `Visible`
 */
enum class HitokotoTransitionPhase {
    Visible,
    Exiting,
    Loading,
    Entering
}

@Immutable
data class HitokotoUiState(
    val settings: HitokotoSettings = HitokotoSettings(),
    val currentQuote: HitokotoQuote? = null,
    val quoteVersion: Int = 0,
    val phase: HitokotoTransitionPhase = HitokotoTransitionPhase.Visible,
    val transitionToken: Long = 0L,
    val statusHint: String? = null
) {
    val isFetching: Boolean get() = phase == HitokotoTransitionPhase.Loading
    val isTransitioning: Boolean get() = phase != HitokotoTransitionPhase.Visible
}

/**
 * Pure, testable coroutine state-machine engine driving Hitokoto's strict two-phase switching
 * and foreground-aware automatic refresh without high-frequency polling.
 */
class HitokotoStateMachine(
    private val scope: CoroutineScope,
    private val fetchInitialQuote: suspend () -> HitokotoQuote?,
    private val fetchSwitchQuote: suspend (HitokotoQuote?) -> HitokotoFetchResult,
    private val prefetchQuietly: suspend () -> Unit = {},
    private val saveSettings: (HitokotoSettings) -> Unit = {},
    initialSettings: HitokotoSettings = HitokotoSettings(),
    initialCachedQuote: HitokotoQuote? = null,
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val exitWatchdogMs: Long = 520L,
    private val enterWatchdogMs: Long = 760L
) {
    private val requestIdGen = AtomicLong(0L)
    @Volatile private var activeRequestId: Long = 0L

    private val _uiState = MutableStateFlow(
        HitokotoUiState(
            settings = initialSettings,
            currentQuote = initialCachedQuote,
            quoteVersion = if (initialCachedQuote != null) 1 else 0,
            phase = HitokotoTransitionPhase.Visible,
            transitionToken = 0L
        )
    )
    val uiState: StateFlow<HitokotoUiState> = _uiState.asStateFlow()

    private var activeFetchJob: Job? = null
    private var watchdogJob: Job? = null
    private var hintClearJob: Job? = null
    private var autoRefreshJob: Job? = null

    private var isAppForeground: Boolean = true
    private var remainingAutoRefreshMs: Long = initialSettings.autoRefreshIntervalMillis
    private var autoRefreshStartedAtMs: Long = 0L

    init {
        if (initialSettings.enabled) {
            if (initialCachedQuote == null) {
                startInitialColdLoad()
            } else {
                // Quietly warm up prefetch queue without triggering any visual jump on startup
                scope.launch(Dispatchers.IO) {
                    if (_uiState.value.settings.enabled) {
                        prefetchQuietly()
                    }
                }
                rescheduleAutoRefresh(resetFullInterval = true)
            }
        }
    }

    private fun startInitialColdLoad() {
        val reqId = requestIdGen.incrementAndGet()
        activeRequestId = reqId
        activeFetchJob?.cancel()
        _uiState.value = _uiState.value.copy(
            phase = HitokotoTransitionPhase.Loading,
            transitionToken = reqId,
            statusHint = null
        )
        activeFetchJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) { fetchInitialQuote() }
            if (reqId != activeRequestId || !_uiState.value.settings.enabled) return@launch
            if (loaded != null && loaded.text.isNotBlank()) {
                _uiState.value = _uiState.value.copy(
                    currentQuote = loaded,
                    quoteVersion = _uiState.value.quoteVersion + 1,
                    phase = HitokotoTransitionPhase.Entering,
                    transitionToken = reqId,
                    statusHint = null
                )
                armEnterWatchdog(reqId)
            } else {
                _uiState.value = _uiState.value.copy(
                    phase = HitokotoTransitionPhase.Visible,
                    transitionToken = reqId
                )
            }
        }
    }

    /**
     * Initiates a strict two-phase quote switch (used identically for manual clicks and auto-refresh).
     * Ignored while any exit, load, or enter transition is already in progress.
     */
    fun requestQuoteSwitch(): Boolean {
        val snap = _uiState.value
        if (!snap.settings.enabled) return false
        if (snap.phase != HitokotoTransitionPhase.Visible) return false

        // Cancel any pending auto-refresh timer so manual & auto never overlap
        cancelAutoRefreshJobOnly()

        if (snap.currentQuote == null) {
            startInitialColdLoad()
            return true
        }

        val reqId = requestIdGen.incrementAndGet()
        activeRequestId = reqId
        activeFetchJob?.cancel()
        watchdogJob?.cancel()
        hintClearJob?.cancel()

        // Phase 1: Exit old quote FIRST — DO NOT fetch network data yet!
        _uiState.value = snap.copy(
            phase = HitokotoTransitionPhase.Exiting,
            transitionToken = reqId,
            statusHint = null
        )
        armExitWatchdog(reqId)
        return true
    }

    /**
     * Called by the active UI layer strictly when the exit animation reaches `alpha = 0f` (fully hidden).
     * Only then does Phase 2 (`Loading`) begin fetching the fresh quote on [Dispatchers.IO].
     */
    fun onExitAnimationCompleted(token: Long) {
        val snap = _uiState.value
        if (token != activeRequestId || snap.phase != HitokotoTransitionPhase.Exiting) return
        watchdogJob?.cancel()
        watchdogJob = null

        _uiState.value = snap.copy(
            phase = HitokotoTransitionPhase.Loading,
            transitionToken = token
        )

        val previousQuote = snap.currentQuote
        activeFetchJob?.cancel()
        activeFetchJob = scope.launch {
            val result = withContext(Dispatchers.IO) {
                fetchSwitchQuote(previousQuote)
            }
            // Guard against stale late-arriving responses or disabled master switch
            if (token != activeRequestId || !_uiState.value.settings.enabled) return@launch

            when (result) {
                is HitokotoFetchResult.Success -> {
                    _uiState.value = _uiState.value.copy(
                        currentQuote = result.quote,
                        quoteVersion = _uiState.value.quoteVersion + 1,
                        phase = HitokotoTransitionPhase.Entering,
                        transitionToken = token,
                        statusHint = null
                    )
                }

                is HitokotoFetchResult.Failure -> {
                    // Never stay stuck blank on failure: keep previous quote & re-emerge with subtle hint
                    _uiState.value = _uiState.value.copy(
                        currentQuote = previousQuote ?: _uiState.value.currentQuote,
                        phase = HitokotoTransitionPhase.Entering,
                        transitionToken = token,
                        statusHint = result.reason
                    )
                    scheduleHintAutoClear(token)
                }
            }
            armEnterWatchdog(token)
        }
    }

    /**
     * Called by the active UI layer strictly when the single enter animation settles at `alpha = 1f`.
     */
    fun onEnterAnimationCompleted(token: Long) {
        val snap = _uiState.value
        if (token != activeRequestId || snap.phase != HitokotoTransitionPhase.Entering) return
        watchdogJob?.cancel()
        watchdogJob = null

        _uiState.value = snap.copy(
            phase = HitokotoTransitionPhase.Visible,
            transitionToken = token
        )

        rescheduleAutoRefresh(resetFullInterval = true)

        // Warm prefetch cache quietly AFTER enter finishes so next click is snappy
        scope.launch(Dispatchers.IO) {
            if (_uiState.value.settings.enabled) {
                prefetchQuietly()
            }
        }
    }

    fun setAppForeground(foreground: Boolean) {
        if (isAppForeground == foreground) return
        isAppForeground = foreground
        if (!foreground) {
            // Pause auto-refresh timer and remember remaining time
            if (autoRefreshJob?.isActive == true && autoRefreshStartedAtMs > 0L) {
                val elapsed = (clockElapsedMs() - autoRefreshStartedAtMs).coerceAtLeast(0L)
                remainingAutoRefreshMs = (remainingAutoRefreshMs - elapsed).coerceAtLeast(1_000L)
            }
            cancelAutoRefreshJobOnly()
        } else {
            // Resume auto-refresh with remaining delay (only if currently Visible & enabled)
            rescheduleAutoRefresh(resetFullInterval = false)
        }
    }

    fun updateSettings(transform: (HitokotoSettings) -> HitokotoSettings) {
        val prev = _uiState.value.settings
        val rawNext = transform(prev)
        val minutesChangedOnly = !rawNext.autoRefreshIntervalCustomized &&
            rawNext.autoRefreshIntervalMinutes != prev.autoRefreshIntervalMinutes &&
            rawNext.autoRefreshIntervalSeconds == prev.autoRefreshIntervalSeconds
        val normalizedSeconds = if (minutesChangedOnly) {
            rawNext.safeAutoRefreshIntervalMinutes * 60
        } else {
            rawNext.safeAutoRefreshIntervalSeconds
        }
        val normalizedMinutes = if (minutesChangedOnly) {
            rawNext.safeAutoRefreshIntervalMinutes
        } else {
            ((normalizedSeconds + 59) / 60).coerceIn(
                HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
                HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
            )
        }
        val next = rawNext.copy(
            autoRefreshIntervalMinutes = normalizedMinutes,
            autoRefreshIntervalSeconds = normalizedSeconds
        )
        if (next == prev) return
        saveSettings(next)

        if (!next.enabled) {
            activeRequestId = requestIdGen.incrementAndGet()
            activeFetchJob?.cancel()
            activeFetchJob = null
            watchdogJob?.cancel()
            watchdogJob = null
            hintClearJob?.cancel()
            cancelAutoRefreshJobOnly()
            _uiState.value = _uiState.value.copy(
                settings = next,
                phase = HitokotoTransitionPhase.Visible,
                statusHint = null
            )
            return
        }

        _uiState.value = _uiState.value.copy(settings = next)

        if (!prev.enabled && _uiState.value.currentQuote == null) {
            startInitialColdLoad()
            return
        }

        val intervalChanged = prev.safeAutoRefreshIntervalSeconds != next.safeAutoRefreshIntervalSeconds
        val autoSwitchChanged = prev.effectiveAutoRefresh != next.effectiveAutoRefresh
        if (intervalChanged || autoSwitchChanged) {
            rescheduleAutoRefresh(resetFullInterval = true)
        }
    }

    private fun armExitWatchdog(token: Long) {
        watchdogJob?.cancel()
        if (exitWatchdogMs <= 0L) return
        val timeout = if (_uiState.value.settings.effectiveShatterTransition) {
            maxOf(exitWatchdogMs, 1_100L)
        } else {
            exitWatchdogMs
        }
        watchdogJob = scope.launch {
            delay(timeout)
            if (token == activeRequestId && _uiState.value.phase == HitokotoTransitionPhase.Exiting) {
                onExitAnimationCompleted(token)
            }
        }
    }

    private fun armEnterWatchdog(token: Long) {
        watchdogJob?.cancel()
        if (enterWatchdogMs <= 0L) return
        val timeout = if (_uiState.value.settings.effectiveShatterTransition) {
            maxOf(enterWatchdogMs, 1_250L)
        } else {
            enterWatchdogMs
        }
        watchdogJob = scope.launch {
            delay(timeout)
            if (token == activeRequestId && _uiState.value.phase == HitokotoTransitionPhase.Entering) {
                onEnterAnimationCompleted(token)
            }
        }
    }

    private fun scheduleHintAutoClear(token: Long) {
        hintClearJob?.cancel()
        hintClearJob = scope.launch {
            delay(2_800L)
            if (token == activeRequestId && _uiState.value.statusHint != null) {
                _uiState.value = _uiState.value.copy(statusHint = null)
            }
        }
    }

    private fun cancelAutoRefreshJobOnly() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        autoRefreshStartedAtMs = 0L
    }

    private fun rescheduleAutoRefresh(resetFullInterval: Boolean) {
        cancelAutoRefreshJobOnly()
        val settings = _uiState.value.settings
        if (!settings.effectiveAutoRefresh || !isAppForeground) {
            if (resetFullInterval) {
                remainingAutoRefreshMs = settings.autoRefreshIntervalMillis
            }
            return
        }
        if (resetFullInterval || remainingAutoRefreshMs <= 0L || remainingAutoRefreshMs > settings.autoRefreshIntervalMillis) {
            remainingAutoRefreshMs = settings.autoRefreshIntervalMillis
        }
        val waitMs = remainingAutoRefreshMs.coerceAtLeast(1_000L)
        autoRefreshStartedAtMs = clockElapsedMs()
        autoRefreshJob = scope.launch {
            delay(waitMs)
            autoRefreshStartedAtMs = 0L
            remainingAutoRefreshMs = _uiState.value.settings.autoRefreshIntervalMillis
            val current = _uiState.value
            if (isAppForeground && current.settings.effectiveAutoRefresh && current.phase == HitokotoTransitionPhase.Visible) {
                requestQuoteSwitch()
            }
        }
    }

    fun cancelAll() {
        activeFetchJob?.cancel()
        watchdogJob?.cancel()
        hintClearJob?.cancel()
        cancelAutoRefreshJobOnly()
    }
}

/**
 * Shared Activity-scoped ViewModel owning the single authoritative [HitokotoStateMachine],
 * persisted settings, encrypted-free local quote cache, and foreground lifecycle hooks.
 */
class HitokotoViewModel(application: Application) : AndroidViewModel(application) {

    private val store = HitokotoSettingsStore(application)
    private val repository = HitokotoRepository(settingsStore = store)

    private val machine = HitokotoStateMachine(
        scope = viewModelScope,
        fetchInitialQuote = { repository.nextQuote(currentQuote = null) ?: repository.cachedInitialQuote() },
        fetchSwitchQuote = { current -> repository.fetchForSwitch(current) },
        prefetchQuietly = { repository.prefetchIfNeeded() },
        saveSettings = { store.save(it) },
        initialSettings = store.load(),
        initialCachedQuote = store.loadLastQuote()
    )

    val uiState: StateFlow<HitokotoUiState> = machine.uiState

    fun requestNextQuote() {
        machine.requestQuoteSwitch()
    }

    fun onExitAnimationCompleted(token: Long) {
        machine.onExitAnimationCompleted(token)
    }

    fun onEnterAnimationCompleted(token: Long) {
        machine.onEnterAnimationCompleted(token)
    }

    fun setAppForeground(foreground: Boolean) {
        machine.setAppForeground(foreground)
    }

    fun setMasterEnabled(enabled: Boolean) {
        machine.updateSettings { it.copy(enabled = enabled) }
    }

    fun setFloatingEnabled(enabled: Boolean) {
        machine.updateSettings { it.copy(floatingEnabled = enabled) }
    }

    fun setWaterTransitionEnabled(enabled: Boolean) {
        machine.updateSettings { it.copy(waterTransitionEnabled = enabled) }
    }

    /**
     * Switches transition effect style (`水面沉浮` / `击散重组` / `简洁淡入淡出`) immediately without
     * resetting the displayed quote or triggering any network fetch.
     */
    fun setTransitionMode(enabled: Boolean, style: HitokotoTransitionStyle) {
        machine.updateSettings {
            it.copy(
                waterTransitionEnabled = enabled,
                transitionStyle = style
            )
        }
    }

    fun setIdleTitleTakeoverEnabled(enabled: Boolean) {
        machine.updateSettings { it.copy(idleTitleTakeoverEnabled = enabled) }
    }

    fun setAutoRefreshEnabled(enabled: Boolean) {
        machine.updateSettings { it.copy(autoRefreshEnabled = enabled) }
    }

    fun setAutoRefreshIntervalSeconds(seconds: Int) {
        val safeSec = seconds.coerceIn(
            HitokotoSettings.MIN_AUTO_REFRESH_SECONDS,
            HitokotoSettings.MAX_AUTO_REFRESH_SECONDS
        )
        val derivedMin = ((safeSec + 59) / 60).coerceIn(
            HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
            HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
        )
        machine.updateSettings {
            it.copy(
                autoRefreshIntervalSeconds = safeSec,
                autoRefreshIntervalMinutes = derivedMin,
                autoRefreshIntervalCustomized = true
            )
        }
    }

    fun setAutoRefreshIntervalMinutes(minutes: Int) {
        val safeMin = minutes.coerceIn(
            HitokotoSettings.MIN_AUTO_REFRESH_MINUTES,
            HitokotoSettings.MAX_AUTO_REFRESH_MINUTES
        )
        setAutoRefreshIntervalSeconds(safeMin * 60)
    }

    override fun onCleared() {
        super.onCleared()
        machine.cancelAll()
    }
}

/**
 * Runtime coordinator passed down via [LocalHitokotoAmbient] so every [ProgressivePageScaffold]
 * shares ONE authoritative Hitokoto quote, ONE state machine, ONE settings snapshot, and ONE
 * synchronized 10-second idle title takeover progress without competing state machines.
 */
@Immutable
data class HitokotoAmbientState(
    val uiState: HitokotoUiState = HitokotoUiState(),
    val idleTakeoverProgress: Float = 0f,
    val isAppForeground: Boolean = true,
    val onRequestNextQuote: () -> Unit = {},
    val onExitAnimationCompleted: (Long) -> Unit = {},
    val onEnterAnimationCompleted: (Long) -> Unit = {},
    val onPageScrollCollapseChanged: (Float) -> Unit = {},
    val onUserInteraction: () -> Unit = {}
)

val LocalHitokotoAmbient = staticCompositionLocalOf { HitokotoAmbientState() }
val LocalIsActivePage = staticCompositionLocalOf { true }
