package com.liquidglass.app.feature.hitokoto

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.liquidglass.app.data.hitokoto.HitokotoQuote
import com.liquidglass.app.data.hitokoto.HitokotoRepository
import com.liquidglass.app.data.hitokoto.HitokotoSettings
import com.liquidglass.app.data.hitokoto.HitokotoSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class HitokotoUiState(
    val settings: HitokotoSettings = HitokotoSettings(),
    val currentQuote: HitokotoQuote? = null,
    val quoteVersion: Int = 0,
    val isFetching: Boolean = false
)

/**
 * Shared Activity-scoped ViewModel managing Hitokoto API fetching, caching, rate-limited switching,
 * and persisted settings. Page switches never re-trigger fetches; disabling the master switch
 * cancels active fetches immediately and stops all Hitokoto background activity.
 */
class HitokotoViewModel(application: Application) : AndroidViewModel(application) {

    private val store = HitokotoSettingsStore(application)
    private val repository = HitokotoRepository(settingsStore = store)

    private val _uiState = MutableStateFlow(
        HitokotoUiState(
            settings = store.load(),
            currentQuote = store.loadLastQuote(),
            quoteVersion = if (store.loadLastQuote() != null) 1 else 0
        )
    )
    val uiState: StateFlow<HitokotoUiState> = _uiState.asStateFlow()

    private var activeFetchJob: Job? = null
    private var initialLoadTriggered = false

    init {
        if (_uiState.value.settings.enabled) {
            triggerInitialLoadIfNeeded()
        }
    }

    private fun triggerInitialLoadIfNeeded() {
        if (initialLoadTriggered || !_uiState.value.settings.enabled) return
        initialLoadTriggered = true
        activeFetchJob?.cancel()
        activeFetchJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isFetching = true)
            val fetched = withContext(Dispatchers.IO) {
                repository.nextQuote(currentQuote = null)
            }
            if (!_uiState.value.settings.enabled) {
                _uiState.value = _uiState.value.copy(isFetching = false)
                return@launch
            }
            val effective = fetched ?: _uiState.value.currentQuote ?: repository.cachedInitialQuote()
            _uiState.value = _uiState.value.copy(
                currentQuote = effective,
                quoteVersion = _uiState.value.quoteVersion + 1,
                isFetching = false
            )
            // Quietly warm up prefetch queue so the first manual tap switches instantaneously
            launch(Dispatchers.IO) {
                if (_uiState.value.settings.enabled) {
                    repository.prefetchIfNeeded()
                }
            }
        }
    }

    /**
     * Called when the user clicks the Hitokoto strip.
     * Cancels any superseded request cleanly, returns next cached/fetched quote without pile-up,
     * and preserves the previous valid quote if network fails.
     */
    fun requestNextQuote(onReady: ((HitokotoQuote) -> Unit)? = null) {
        if (!_uiState.value.settings.enabled) return
        activeFetchJob?.cancel()
        activeFetchJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isFetching = true)
            val current = _uiState.value.currentQuote
            val next = withContext(Dispatchers.IO) {
                repository.nextQuote(currentQuote = current)
            }
            if (!_uiState.value.settings.enabled) {
                _uiState.value = _uiState.value.copy(isFetching = false)
                return@launch
            }
            val resolved = next ?: current ?: repository.cachedInitialQuote()
            if (resolved != null) {
                _uiState.value = _uiState.value.copy(
                    currentQuote = resolved,
                    quoteVersion = _uiState.value.quoteVersion + 1,
                    isFetching = false
                )
                onReady?.invoke(resolved)
            } else {
                _uiState.value = _uiState.value.copy(isFetching = false)
            }
            launch(Dispatchers.IO) {
                if (_uiState.value.settings.enabled) {
                    repository.prefetchIfNeeded()
                }
            }
        }
    }

    fun setMasterEnabled(enabled: Boolean) {
        val next = _uiState.value.settings.copy(enabled = enabled)
        store.save(next)
        if (!enabled) {
            activeFetchJob?.cancel()
            activeFetchJob = null
            _uiState.value = _uiState.value.copy(settings = next, isFetching = false)
        } else {
            _uiState.value = _uiState.value.copy(settings = next)
            if (_uiState.value.currentQuote == null) {
                initialLoadTriggered = false
                triggerInitialLoadIfNeeded()
            }
        }
    }

    fun setFloatingEnabled(enabled: Boolean) {
        val next = _uiState.value.settings.copy(floatingEnabled = enabled)
        store.save(next)
        _uiState.value = _uiState.value.copy(settings = next)
    }

    fun setWaterTransitionEnabled(enabled: Boolean) {
        val next = _uiState.value.settings.copy(waterTransitionEnabled = enabled)
        store.save(next)
        _uiState.value = _uiState.value.copy(settings = next)
    }

    fun setIdleTitleTakeoverEnabled(enabled: Boolean) {
        val next = _uiState.value.settings.copy(idleTitleTakeoverEnabled = enabled)
        store.save(next)
        _uiState.value = _uiState.value.copy(settings = next)
    }
}

/**
 * Runtime coordinator passed down via [LocalHitokotoAmbient] so every [ProgressivePageScaffold]
 * shares ONE authoritative Hitokoto quote, ONE settings snapshot, and ONE synchronized
 * 10-second idle title takeover progress without competing state machines.
 */
@Immutable
data class HitokotoAmbientState(
    val uiState: HitokotoUiState = HitokotoUiState(),
    val idleTakeoverProgress: Float = 0f,
    val onRequestNextQuote: () -> Unit = {},
    val onPageScrollCollapseChanged: (Float) -> Unit = {},
    val onUserInteraction: () -> Unit = {}
)

val LocalHitokotoAmbient = staticCompositionLocalOf { HitokotoAmbientState() }
val LocalIsActivePage = staticCompositionLocalOf { true }
