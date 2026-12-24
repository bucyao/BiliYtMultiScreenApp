package com.multiview.app.player

import com.multiview.app.data.CollectionMeta
import com.multiview.app.data.MediaItem
import com.multiview.app.data.ProgressRecord
import com.multiview.app.data.WindowSlot
import kotlin.random.Random

/**
 * Pure playlist state controller implementing:
 * - Sequential & Fisher-Yates full-cycle non-repeating shuffle with 200-entry history stack.
 * - Near-end resume rewind (if <5s remaining on a >15s video, rewind 10s).
 * - Cross-page progress protection (do not overwrite saved progress pointing to an unloaded page).
 * - Safe single-video-to-collection upgrade.
 * - Restarting fallback timer cleanly when re-enabling autoPlayNext after reaching the end.
 */
object PlaylistController {

    private const val MAX_HISTORY = 200

    fun buildShuffledPool(total: Int, excludeIndex: Int): List<Int> {
        if (total <= 1) return emptyList()
        val list = (0 until total).filter { it != excludeIndex }.toMutableList()
        // Fisher-Yates shuffle
        for (i in list.lastIndex downTo 1) {
            val j = Random.nextInt(i + 1)
            val tmp = list[i]
            list[i] = list[j]
            list[j] = tmp
        }
        return list
    }

    fun computeResumeStart(
        collection: CollectionMeta,
        saved: ProgressRecord?
    ): Triple<Int, Int, Boolean> {
        if (saved == null || collection.items.isEmpty()) {
            return Triple(0, 0, false)
        }

        // 1. Try matching by itemKey first
        val keyIdx = if (saved.itemKey.isNotBlank()) {
            collection.items.indexOfFirst { it.dedupKey() == saved.itemKey }
        } else {
            -1
        }

        val resolvedIdx = when {
            keyIdx >= 0 -> keyIdx
            saved.index in collection.items.indices -> saved.index
            else -> -1
        }

        // Cross-page protection: saved progress points to an item not yet loaded in current pages
        if (resolvedIdx < 0) {
            return Triple(0, 0, true)
        }

        val item = collection.items[resolvedIdx]
        val dur = item.duration
        val adjustedSec = if (dur > 15 && saved.sec >= dur - 5) {
            (saved.sec - 10).coerceAtLeast(0)
        } else {
            saved.sec.coerceAtLeast(0)
        }
        return Triple(resolvedIdx, adjustedSec, false)
    }

    /**
     * Checks whether saving progress is allowed (blocks overwriting an unloaded cross-page bookmark).
     */
    fun shouldSkipProgressWrite(slot: WindowSlot): Boolean {
        if (slot.skipCleanupSave) return true
        if (slot.pendingCrossPageIndex != null || !slot.pendingCrossPageKey.isNullOrBlank()) {
            return true
        }
        return false
    }

    /**
     * Advances to the next episode respecting loop & Fisher-Yates shuffle pool.
     * Returns null if at the end of a non-looping sequential playlist.
     */
    fun nextEpisode(slot: WindowSlot): WindowSlot? {
        val col = slot.collection ?: return null
        val total = col.items.size
        if (total <= 0) return null

        val newHistory = (slot.shuffleHistory + slot.currentIndex).takeLast(MAX_HISTORY)

        if (slot.shuffleEnabled && total > 1) {
            var pool = slot.shufflePool.filter { it in 0 until total && it != slot.currentIndex }
            if (pool.isEmpty()) {
                if (!slot.loopEnabled && slot.shuffleHistory.size >= total - 1) {
                    return null
                }
                pool = buildShuffledPool(total, slot.currentIndex)
            }
            val nextIdx = pool.firstOrNull() ?: return null
            val remaining = pool.drop(1)
            return slot.copy(
                currentIndex = nextIdx,
                currentSec = 0,
                initialSeekSec = 0,
                durationSec = col.items[nextIdx].duration,
                shufflePool = remaining,
                shuffleHistory = newHistory,
                fallbackTimerToken = System.nanoTime(),
                reloadToken = System.nanoTime()
            )
        }

        val nextIdx = slot.currentIndex + 1
        if (nextIdx >= total) {
            if (!slot.loopEnabled) return null
            return slot.copy(
                currentIndex = 0,
                currentSec = 0,
                initialSeekSec = 0,
                durationSec = col.items[0].duration,
                shuffleHistory = newHistory,
                fallbackTimerToken = System.nanoTime(),
                reloadToken = System.nanoTime()
            )
        }

        return slot.copy(
            currentIndex = nextIdx,
            currentSec = 0,
            initialSeekSec = 0,
            durationSec = col.items[nextIdx].duration,
            shuffleHistory = newHistory,
            fallbackTimerToken = System.nanoTime(),
            reloadToken = System.nanoTime()
        )
    }

    /**
     * Steps back to the previous episode (using 200-entry history stack when shuffle is enabled).
     */
    fun prevEpisode(slot: WindowSlot): WindowSlot? {
        val col = slot.collection ?: return null
        val total = col.items.size
        if (total <= 0) return null

        if (slot.shuffleEnabled && slot.shuffleHistory.isNotEmpty()) {
            val prevIdx = slot.shuffleHistory.last().coerceIn(0, total - 1)
            val remainingHistory = slot.shuffleHistory.dropLast(1)
            return slot.copy(
                currentIndex = prevIdx,
                currentSec = 0,
                initialSeekSec = 0,
                durationSec = col.items[prevIdx].duration,
                shuffleHistory = remainingHistory,
                fallbackTimerToken = System.nanoTime(),
                reloadToken = System.nanoTime()
            )
        }

        val prevIdx = if (slot.currentIndex > 0) {
            slot.currentIndex - 1
        } else if (slot.loopEnabled) {
            total - 1
        } else {
            return null
        }

        return slot.copy(
            currentIndex = prevIdx,
            currentSec = 0,
            initialSeekSec = 0,
            durationSec = col.items[prevIdx].duration,
            fallbackTimerToken = System.nanoTime(),
            reloadToken = System.nanoTime()
        )
    }

    /**
     * Jumps directly to a specific index and start second.
     */
    fun jumpTo(slot: WindowSlot, targetIndex: Int, startSec: Int = 0): WindowSlot {
        val col = slot.collection ?: return slot
        if (col.items.isEmpty()) return slot
        val safeIdx = targetIndex.coerceIn(0, col.items.lastIndex)
        val safeSec = startSec.coerceAtLeast(0)
        val newHistory = if (safeIdx != slot.currentIndex) {
            (slot.shuffleHistory + slot.currentIndex).takeLast(MAX_HISTORY)
        } else {
            slot.shuffleHistory
        }
        return slot.copy(
            currentIndex = safeIdx,
            currentSec = safeSec,
            initialSeekSec = safeSec,
            durationSec = col.items[safeIdx].duration,
            shuffleHistory = newHistory,
            pendingCrossPageIndex = null,
            pendingCrossPageKey = null,
            fallbackTimerToken = System.nanoTime(),
            reloadToken = System.nanoTime()
        )
    }

    /**
     * Parses time jump expressions: "90", "1:30", "01:02:03", "+15", "-10".
     */
    fun parseTimeExpression(expr: String, currentSec: Int): Int? {
        val t = expr.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("+") || t.startsWith("-")) {
            val delta = t.toIntOrNull() ?: return null
            return (currentSec + delta).coerceAtLeast(0)
        }
        if (t.contains(":")) {
            val parts = t.split(":").map { it.trim().toIntOrNull() ?: return null }
            return when (parts.size) {
                2 -> (parts[0] * 60 + parts[1]).coerceAtLeast(0)
                3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]).coerceAtLeast(0)
                else -> null
            }
        }
        return t.toIntOrNull()?.coerceAtLeast(0)
    }

    /**
     * Deletes the current episode from a collection slot and selects the next episode cleanly.
     */
    fun deleteCurrentEpisode(slot: WindowSlot): Pair<WindowSlot?, MediaItem?> {
        val col = slot.collection ?: return Pair(null, null)
        if (col.items.isEmpty() || slot.currentIndex !in col.items.indices) return Pair(null, null)

        val deletedIdx = slot.currentIndex
        val deletedItem = col.items[deletedIdx]
        val newItems = col.items.toMutableList().apply { removeAt(deletedIdx) }

        if (newItems.isEmpty()) {
            return Pair(null, deletedItem)
        }

        val updatedCol = col.copy(
            items = newItems,
            totalCount = newItems.size
        )

        val nextIdx = if (slot.shuffleEnabled && newItems.size > 1) {
            val adjustedPool = slot.shufflePool
                .filter { it != deletedIdx }
                .map { if (it > deletedIdx) it - 1 else it }
                .filter { it in newItems.indices }
            adjustedPool.firstOrNull() ?: Random.nextInt(newItems.size)
        } else {
            deletedIdx.coerceAtMost(newItems.lastIndex)
        }

        val updatedPool = slot.shufflePool
            .filter { it != deletedIdx }
            .map { if (it > deletedIdx) it - 1 else it }
            .filter { it in newItems.indices && it != nextIdx }

        val updatedHistory = slot.shuffleHistory
            .filter { it != deletedIdx }
            .map { if (it > deletedIdx) it - 1 else it }
            .filter { it in newItems.indices }

        val updatedSlot = slot.copy(
            collection = updatedCol,
            currentIndex = nextIdx,
            currentSec = 0,
            initialSeekSec = 0,
            durationSec = newItems[nextIdx].duration,
            shufflePool = updatedPool,
            shuffleHistory = updatedHistory,
            fallbackTimerToken = System.nanoTime(),
            reloadToken = System.nanoTime()
        )
        return Pair(updatedSlot, deletedItem)
    }
}
