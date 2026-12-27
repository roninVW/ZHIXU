package com.zhixu.app.feature.homework.geometric

import androidx.compose.runtime.Immutable
import com.zhixu.app.data.homework.HomeworkSyncResult
import com.zhixu.app.data.homework.HomeworkSyncScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Immutable
data class HomeworkRefreshState(
    val isPullRefreshing: Boolean = false,
    val isRefreshing: Boolean = false,
    val activeScope: HomeworkSyncScope? = null,
    val lastCompletedAtMillis: Long = 0L,
    val lastElapsedMs: Long = 0L,
    val lastErrorMessage: String? = null
)

/**
 * Unified refresh controller for the Homework page:
 * - Single-flight request coalescing: prevents duplicate pull-to-refresh or simultaneous button+pull
 *   requests from spawning competing network storms.
 * - Guarantees [HomeworkRefreshState.isPullRefreshing] & [HomeworkRefreshState.isRefreshing] always
 *   reset cleanly on success, failure, or cancellation.
 * - Forwards verified status changes from refresh outcomes into [HomeworkAnimationQueue] strictly
 *   when real status transitions occur.
 */
class HomeworkRefreshController(
    private val scope: CoroutineScope,
    private val animationQueue: HomeworkAnimationQueue
) {
    private val mutex = Mutex()
    private var activeDeferred: Deferred<Result<HomeworkSyncResult>>? = null
    private var activeScope: HomeworkSyncScope? = null

    private val _state = MutableStateFlow(HomeworkRefreshState())
    val state: StateFlow<HomeworkRefreshState> = _state.asStateFlow()

    /**
     * Requests a coalesced refresh. If an equivalent or broader refresh (`ALL`) is already running,
     * awaits that existing in-flight request instead of starting a duplicate fetch.
     */
    suspend fun refresh(
        syncScope: HomeworkSyncScope,
        fromPullToRefresh: Boolean,
        orderedVisibleKeysProvider: () -> List<String>,
        executeSync: suspend (HomeworkSyncScope) -> HomeworkSyncResult
    ): HomeworkSyncResult {
        var joinExisting: Deferred<Result<HomeworkSyncResult>>? = null
        var createdDeferred: Deferred<Result<HomeworkSyncResult>>? = null

        mutex.withLock {
            val existing = activeDeferred
            val runningScope = activeScope
            if (existing != null && existing.isActive && coversScope(runningScope, syncScope)) {
                joinExisting = existing
                if (fromPullToRefresh && !_state.value.isPullRefreshing) {
                    _state.value = _state.value.copy(isPullRefreshing = true)
                }
            } else {
                // If an existing narrower refresh is active and caller wants ALL, join it cleanly rather than racing
                if (existing != null && existing.isActive) {
                    joinExisting = existing
                    if (fromPullToRefresh && !_state.value.isPullRefreshing) {
                        _state.value = _state.value.copy(isPullRefreshing = true)
                    }
                } else {
                    _state.value = _state.value.copy(
                        isPullRefreshing = fromPullToRefresh,
                        isRefreshing = true,
                        activeScope = syncScope,
                        lastErrorMessage = null
                    )
                    val deferred = scope.async {
                        try {
                            Result.success(executeSync(syncScope))
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                    }
                    activeDeferred = deferred
                    activeScope = syncScope
                    createdDeferred = deferred
                }
            }
        }

        if (joinExisting != null) {
            return try {
                joinExisting.await().getOrThrow()
            } finally {
                if (fromPullToRefresh) {
                    mutex.withLock {
                        if (activeDeferred == null || activeDeferred?.isActive == false) {
                            _state.value = _state.value.copy(isPullRefreshing = false)
                        }
                    }
                }
            }
        }

        val ownDeferred = createdDeferred!!
        return try {
            val result = ownDeferred.await().getOrThrow()
            if (!result.authExpired && result.statusChanges.isNotEmpty()) {
                val orderedKeys = orderedVisibleKeysProvider()
                animationQueue.enqueueStatusChanges(
                    changes = result.statusChanges,
                    orderedListKeys = orderedKeys
                )
            }
            val errMsg = when (syncScope) {
                HomeworkSyncScope.WORKS_ONLY -> result.workSyncError
                HomeworkSyncScope.EXAMS_ONLY -> result.examSyncError
                HomeworkSyncScope.ALL -> result.workSyncError ?: result.examSyncError
            }
            _state.value = _state.value.copy(
                lastCompletedAtMillis = System.currentTimeMillis(),
                lastElapsedMs = result.elapsedMs,
                lastErrorMessage = errMsg
            )
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            _state.value = _state.value.copy(
                lastErrorMessage = err.message ?: "刷新失败，请重试"
            )
            throw err
        } finally {
            mutex.withLock {
                if (activeDeferred === ownDeferred) {
                    activeDeferred = null
                    activeScope = null
                }
                _state.value = _state.value.copy(
                    isPullRefreshing = false,
                    isRefreshing = false,
                    activeScope = null
                )
            }
        }
    }

    private fun coversScope(running: HomeworkSyncScope?, requested: HomeworkSyncScope): Boolean {
        if (running == null) return false
        return running == HomeworkSyncScope.ALL || running == requested
    }
}
