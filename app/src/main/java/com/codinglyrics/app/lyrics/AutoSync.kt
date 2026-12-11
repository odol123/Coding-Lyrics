package com.codinglyrics.app.lyrics

import com.codinglyrics.app.audio.AudioAnalysis
import com.codinglyrics.app.model.LyricLine
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Places lyric lines on detected audio onsets. When there are enough onsets we
 * spread the lines across them; otherwise we distribute by text length inside
 * the active region and snap to the nearest onset.
 */
object AutoSync {

    fun resolve(
        lyrics: List<LyricLine>,
        analysis: AudioAnalysis,
        offsetMs: Long = 0L
    ): List<Long> {
        if (lyrics.isEmpty()) return emptyList()
        val duration = analysis.durationMs.coerceAtLeast(1_000L)
        val start = (analysis.activeStartMs + offsetMs).coerceIn(0L, duration - 500L)
        val end = (analysis.activeEndMs + offsetMs).coerceIn(start + 300L, duration)
        val candidates = (analysis.segments.map { it.startMs } + analysis.onsets)
            .map { it + offsetMs }
            .filter { it in start..end }
            .distinct()
            .sorted()

        val n = lyrics.size
        val starts = LongArray(n)
        if (candidates.size >= n) {
            for (i in 0 until n) {
                val index = if (n == 1) {
                    0
                } else {
                    (i.toFloat() * (candidates.size - 1) / (n - 1)).roundToInt()
                }
                starts[i] = candidates[index.coerceIn(0, candidates.size - 1)]
            }
        } else {
            val weights = lyrics.map { max(1, it.text.trim().length) }
            val total = weights.sum().coerceAtLeast(1)
            var accumulated = 0
            for (i in 0 until n) {
                starts[i] = start + (end - start) * accumulated / total
                accumulated += weights[i]
            }
            for (i in 0 until n) {
                val nearest = candidates.minByOrNull { abs(it - starts[i]) }
                if (nearest != null && abs(nearest - starts[i]) <= 700L) {
                    starts[i] = nearest
                }
            }
        }

        val minGap = 180L
        starts[0] = starts[0].coerceAtLeast(0L)
        for (i in 1 until n) {
            starts[i] = max(starts[i], starts[i - 1] + minGap)
        }
        val maxStart = (end - 200L).coerceAtLeast(0L)
        if (starts[n - 1] > maxStart) {
            starts[n - 1] = maxStart
            for (i in n - 2 downTo 0) {
                starts[i] = minOf(starts[i], starts[i + 1] - minGap).coerceAtLeast(0L)
            }
        }
        return starts.toList()
    }
}
