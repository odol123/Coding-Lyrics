package com.codinglyrics.app.audio

/**
 * Builds the export cut list. The intro is removed up to the first lyric and
 * long silent pauses can be dropped from the middle of the song.
 */
object TrimPlanner {

    fun build(
        analysis: AudioAnalysis,
        firstLyricStartMs: Long,
        videoEndMs: Long,
        trimIntroOutro: Boolean,
        removeLongGaps: Boolean,
        leadInMs: Long = 500L,
        gapThresholdMs: Long = 1_500L,
        gapPaddingMs: Long = 300L
    ): TrimPlan? {
        if (!trimIntroOutro && !removeLongGaps) return null
        val end = videoEndMs.coerceAtLeast(1L)
        val start = if (trimIntroOutro && firstLyricStartMs >= 0L) {
            (firstLyricStartMs - leadInMs).coerceIn(0L, end)
        } else {
            0L
        }

        val keep = ArrayList<TimeRange>()
        if (removeLongGaps) {
            var cursor = start
            val cuts = analysis.silences
                .filter {
                    it.endMs > start && it.startMs < end &&
                        it.durationMs >= gapThresholdMs
                }
                .sortedBy { it.startMs }
            for (silence in cuts) {
                val cutStart = (silence.startMs + gapPaddingMs).coerceAtLeast(cursor)
                val cutEnd = (silence.endMs - gapPaddingMs).coerceAtMost(end)
                if (cutEnd <= cutStart) continue
                if (cutStart > cursor) keep += TimeRange(cursor, cutStart)
                cursor = cutEnd
            }
            if (cursor < end) keep += TimeRange(cursor, end)
        } else if (end > start) {
            keep += TimeRange(start, end)
        }

        if (keep.isEmpty()) return null
        val trimmed = keep.sumOf { it.durationMs }
        if (trimmed >= end) return null
        return TrimPlan(keep, end)
    }
}
