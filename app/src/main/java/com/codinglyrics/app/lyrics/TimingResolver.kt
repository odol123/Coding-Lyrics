package com.codinglyrics.app.lyrics

import com.codinglyrics.app.model.LyricLine

/**
 * Fills in timestamps for lines the user did not tap. Tapped lines are anchors;
 * everything between two anchors is spread evenly. Leading lines are pulled back
 * from the first anchor, trailing lines are spaced forward.
 */
object TimingResolver {

    fun resolve(lines: List<LyricLine>, durationMs: Long): List<Long> {
        if (lines.isEmpty()) return emptyList()
        val total = if (durationMs > 0) durationMs else 90_000L
        val result = LongArray(lines.size) { -1L }

        val anchors = lines.indices.filter { lines[it].startMs >= 0 }
        if (anchors.isEmpty()) {
            val step = (total * 0.82 / lines.size).toLong().coerceIn(900L, 12_000L)
            val start = minOf(800L, (total * 0.08).toLong())
            return lines.indices.map { start + it * step }
        }

        anchors.forEach { result[it] = lines[it].startMs }

        // Leading gap: space lines backwards from the first anchor.
        val first = anchors.first()
        if (first > 0) {
            val firstStart = result[first]
            val step = (firstStart / (first + 1)).coerceIn(0L, 8_000L)
            for (i in 0 until first) {
                result[i] = (firstStart - (first - i) * step).coerceAtLeast(0L)
            }
        }

        // Interior gaps.
        for (a in 0 until anchors.size - 1) {
            val startIndex = anchors[a]
            val endIndex = anchors[a + 1]
            val gap = endIndex - startIndex
            if (gap > 1) {
                val from = result[startIndex]
                val to = result[endIndex]
                for (offset in 1 until gap) {
                    result[startIndex + offset] =
                        from + (to - from) * offset / gap
                }
            }
        }

        // Trailing lines.
        val last = anchors.last()
        if (last < lines.size - 1) {
            val remaining = lines.size - 1 - last
            val available = (total - result[last]).coerceAtLeast(0L)
            val step = (available / (remaining + 1)).coerceIn(1_200L, 8_000L)
            for (i in last + 1 until lines.size) {
                result[i] = result[last] + (i - last) * step
            }
        }

        // Keep timestamps strictly increasing.
        for (i in 1 until result.size) {
            if (result[i] <= result[i - 1]) result[i] = result[i - 1] + 150L
        }
        return result.toList()
    }
}
