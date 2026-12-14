package com.c2cwl.mycstore

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

internal const val MIB = 1024L * 1024

internal fun segmentCount(size: Long, limit: Int = 0): Int {
    val automatic = when {
        size < 2 * MIB -> 1
        size < 8 * MIB -> 2
        size < 64 * MIB -> 4
        else -> 8
    }
    return if (limit in 1..8) minOf(automatic, limit) else automatic
}

internal fun segmentRanges(size: Long, count: Int): List<LongRange> =
    List(count) { size * it / count until size * (it + 1) / count }

internal data class Capacity(val tasks: Int = 0, val connections: Int = 0) {
    fun available(limit: Int, requested: Int, resumed: Boolean): Int {
        if (tasks >= limit.coerceIn(1, 4)) return 0
        val free = 12 - connections
        return if (resumed && requested > free) 0 else minOf(requested, free)
    }
}

private val used = MutableStateFlow(Capacity())

// Only the owning worker changes its reservation, after all segment jobs have joined.
internal class DownloadSlots(count: Int) {
    var count = count
        private set

    fun single() {
        if (count == 1) return
        used.update { Capacity(it.tasks, it.connections - count + 1) }
        count = 1
    }
}

// Reserve both limits atomically. A resumed layout waits for enough slots.
internal suspend fun <T> withDownloadSlots(context: Context, task: Transfer, run: suspend (DownloadSlots) -> T): T {
    val size = task.asset().size
    val saved = task.segmentCount.takeIf { it in 1..8 }
    while (true) {
        val (before, count) = used.combine(context.settings.data) { capacity, prefs ->
            val request = saved ?: segmentCount(size, prefs[fileConnections] ?: 0)
            capacity to capacity.available(prefs[simultaneousDownloads] ?: 2, request, saved != null)
        }.first { it.second > 0 }
        if (!used.compareAndSet(before, Capacity(before.tasks + 1, before.connections + count))) continue
        val slots = DownloadSlots(count)
        try {
            return run(slots)
        } finally {
            used.update { Capacity(it.tasks - 1, it.connections - slots.count) }
        }
    }
}

internal class DownloadSpeed {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    fun sample(ms: Long, bytes: Long): Long {
        if (bytes < (samples.lastOrNull()?.second ?: 0L)) samples.clear()
        while (samples.isNotEmpty() && ms - samples.first().first > 3000) samples.removeFirst()
        samples.addLast(ms to bytes)
        val (start, initial) = samples.first()
        return if (ms <= start) 0 else (bytes - initial) * 1000 / (ms - start)
    }
}
