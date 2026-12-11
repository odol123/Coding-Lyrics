package com.codinglyrics.app.audio

data class TimeRange(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Maps between the original song timeline and the trimmed export timeline.
 * [keepRanges] are sorted, non-overlapping ranges of the original audio that
 * survive the cut.
 */
data class TrimPlan(
    val keepRanges: List<TimeRange>,
    val originalDurationMs: Long
) {
    val trimmedDurationMs: Long = keepRanges.sumOf { it.durationMs }

    fun clipTo(endMs: Long): TrimPlan {
        val limit = endMs.coerceAtLeast(0L)
        val clipped = keepRanges.mapNotNull { range ->
            val start = range.startMs.coerceIn(0L, limit)
            val end = range.endMs.coerceIn(0L, limit)
            if (end > start) TimeRange(start, end) else null
        }
        return TrimPlan(clipped, originalDurationMs.coerceAtMost(limit))
    }

    fun toTrimmed(originalMs: Long): Long {
        var elapsed = 0L
        for (range in keepRanges) {
            if (originalMs < range.startMs) return elapsed
            if (originalMs <= range.endMs) return elapsed + (originalMs - range.startMs)
            elapsed += range.durationMs
        }
        return elapsed
    }

    fun toOriginal(trimmedMs: Long): Long {
        if (trimmedMs <= 0L) return keepRanges.firstOrNull()?.startMs ?: 0L
        var elapsed = 0L
        for (range in keepRanges) {
            if (trimmedMs < elapsed + range.durationMs) {
                return range.startMs + (trimmedMs - elapsed)
            }
            elapsed += range.durationMs
        }
        return keepRanges.lastOrNull()?.endMs ?: 0L
    }

    companion object {
        fun full(durationMs: Long): TrimPlan {
            val safe = durationMs.coerceAtLeast(1L)
            return TrimPlan(listOf(TimeRange(0L, safe)), safe)
        }
    }
}
