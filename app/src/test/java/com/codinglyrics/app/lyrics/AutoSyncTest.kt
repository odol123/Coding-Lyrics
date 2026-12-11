package com.codinglyrics.app.lyrics

import com.codinglyrics.app.audio.AudioAnalysis
import com.codinglyrics.app.audio.AudioSegment
import com.codinglyrics.app.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSyncTest {

    private fun analysis(
        segments: List<AudioSegment> = listOf(
            AudioSegment(0L, 3_000L),
            AudioSegment(5_000L, 10_000L)
        ),
        onsets: List<Long> = listOf(0L, 2_000L, 5_000L, 7_000L),
        duration: Long = 10_000L
    ) = AudioAnalysis(
        durationMs = duration,
        activeStartMs = segments.first().startMs,
        activeEndMs = segments.last().endMs,
        segments = segments,
        silences = emptyList(),
        onsets = onsets
    )

    @Test
    fun spreadsLinesAcrossOnsets() {
        val lines = List(4) { LyricLine("line $it") }
        val starts = AutoSync.resolve(lines, analysis())
        assertEquals(4, starts.size)
        assertEquals(0L, starts.first())
        assertTrue(starts.zipWithNext().all { (a, b) -> b > a })
        assertTrue(starts.last() <= 10_000L)
    }

    @Test
    fun weightsWhenFewOnsets() {
        val lines = listOf(
            LyricLine("a"),
            LyricLine("a longer line"),
            LyricLine("b")
        )
        val starts = AutoSync.resolve(lines, analysis(onsets = listOf(0L, 5_000L)))
        assertEquals(3, starts.size)
        assertTrue(starts.zipWithNext().all { (a, b) -> b > a })
        assertTrue(starts.all { it in 0L..10_000L })
    }

    @Test
    fun appliesOffset() {
        val lines = listOf(LyricLine("a"), LyricLine("b"))
        val starts = AutoSync.resolve(lines, analysis(), offsetMs = 500L)
        assertTrue(starts.first() >= 500L)
    }
}
