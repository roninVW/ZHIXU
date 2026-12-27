package com.zhixu.app.feature.homework.geometric

import androidx.compose.runtime.Immutable
import com.zhixu.app.data.homework.HomeworkStatusChange
import com.zhixu.app.data.homework.TaskStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Queued one-shot status transition for a single homework card.
 */
@Immutable
data class QueuedStatusTransition(
    val eventId: Long,
    val taskKey: String,
    val fromStatus: TaskStatus,
    val toStatus: TaskStatus,
    val startDelayMs: Long
)

/**
 * Manages the top-to-bottom 100ms-staggered status transition animation queue for Homework cards.
 *
 * Guarantees:
 * - Strictly driven by verified refresh status diffs ([HomeworkStatusChange]); NEVER fires on
 *   Compose recomposition, list reordering, page re-entry, or unchanged refreshes.
 * - Orders simultaneous updates strictly top-to-bottom using [orderedListKeys] with an exact
 *   **100ms** launch interval between adjacent cards.
 * - Independent of Compose recomposition and LazyColumn scroll state.
 * - Exposes [pinnedTaskKeys] so tasks that transition out of an active status filter (e.g. `TODO`
 *   becoming `SUBMITTED`/`GRADED` while viewing 「未完成」) remain anchored in place until their
 *   4-stage animation finishes cleanly.
 * - Safely coalesces rapid consecutive refreshes and supports instant cancellation on page exit.
 */
class HomeworkAnimationQueue {

    private val eventIdGen = AtomicLong(1L)

    private val _activeTransitions = MutableStateFlow<Map<String, QueuedStatusTransition>>(emptyMap())
    val activeTransitions: StateFlow<Map<String, QueuedStatusTransition>> = _activeTransitions.asStateFlow()

    private val _pinnedTaskKeys = MutableStateFlow<Set<String>>(emptySet())
    val pinnedTaskKeys: StateFlow<Set<String>> = _pinnedTaskKeys.asStateFlow()

    /**
     * Enqueues transitions for tasks whose status genuinely changed during a refresh.
     *
     * @param changes Verified status diffs produced by [HomeworkSyncEngine].
     * @param orderedListKeys Current top-to-bottom order of task keys on screen.
     * @return List of scheduled [QueuedStatusTransition] in playback order.
     */
    @Synchronized
    fun enqueueStatusChanges(
        changes: List<HomeworkStatusChange>,
        orderedListKeys: List<String>
    ): List<QueuedStatusTransition> {
        val validChanges = changes
            .filter { it.fromStatus != it.toStatus }
            .distinctBy { it.taskKey }
        if (validChanges.isEmpty()) return emptyList()

        val indexByKey = HashMap<String, Int>(orderedListKeys.size)
        orderedListKeys.forEachIndexed { idx, key -> indexByKey.putIfAbsent(key, idx) }

        // Sort strictly top-to-bottom by current visual list order; any unmatched key falls after visible ones
        val sorted = validChanges.sortedWith(
            compareBy<HomeworkStatusChange>(
                { indexByKey[it.taskKey] ?: Int.MAX_VALUE },
                { it.taskKey }
            )
        )

        val nextMap = LinkedHashMap(_activeTransitions.value)
        val nextPinned = LinkedHashSet(_pinnedTaskKeys.value)
        val scheduled = ArrayList<QueuedStatusTransition>(sorted.size)

        sorted.forEachIndexed { orderIdx, change ->
            val transition = QueuedStatusTransition(
                eventId = eventIdGen.getAndIncrement(),
                taskKey = change.taskKey,
                fromStatus = change.fromStatus,
                toStatus = change.toStatus,
                startDelayMs = computeStartDelayMs(orderIdx)
            )
            nextMap[change.taskKey] = transition
            nextPinned.add(change.taskKey)
            scheduled.add(transition)
        }

        _activeTransitions.value = nextMap
        _pinnedTaskKeys.value = nextPinned
        return scheduled
    }

    /**
     * Marks a card's transition as completed and releases its pin.
     * Ignores stale callbacks if a newer refresh already superseded [eventId].
     */
    @Synchronized
    fun markCompleted(taskKey: String, eventId: Long) {
        val current = _activeTransitions.value[taskKey] ?: return
        if (current.eventId != eventId) return
        val nextMap = LinkedHashMap(_activeTransitions.value)
        nextMap.remove(taskKey)
        val nextPinned = LinkedHashSet(_pinnedTaskKeys.value)
        nextPinned.remove(taskKey)
        _activeTransitions.value = nextMap
        _pinnedTaskKeys.value = nextPinned
    }

    /**
     * Cancels all pending/running animations immediately (e.g., on page leave, logout, or style reset).
     */
    @Synchronized
    fun cancelAll() {
        if (_activeTransitions.value.isEmpty() && _pinnedTaskKeys.value.isEmpty()) return
        _activeTransitions.value = emptyMap()
        _pinnedTaskKeys.value = emptySet()
    }

    companion object {
        /** Strict 100ms stagger interval between adjacent status-updating cards. */
        const val STAGGER_INTERVAL_MS: Long = 100L

        fun computeStartDelayMs(orderIndex: Int): Long =
            orderIndex.coerceAtLeast(0).toLong() * STAGGER_INTERVAL_MS

        /**
         * Pure helper for computing verified status diffs between two snapshots (useful for both
         * ViewModel reconciliation and unit tests).
         */
        fun detectStatusChanges(
            before: Map<String, TaskStatus>,
            after: Map<String, TaskStatus>
        ): List<HomeworkStatusChange> {
            if (before.isEmpty() || after.isEmpty()) return emptyList()
            val out = mutableListOf<HomeworkStatusChange>()
            for ((key, nextStatus) in after) {
                val prevStatus = before[key] ?: continue
                if (prevStatus != nextStatus) {
                    out.add(HomeworkStatusChange(taskKey = key, fromStatus = prevStatus, toStatus = nextStatus))
                }
            }
            return out
        }
    }
}
