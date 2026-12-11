package com.codinglyrics.app.lyrics

import com.codinglyrics.app.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimingResolverTest {

    @Test
    fun fillsGapBetweenAnchors() {
        val lines = listOf(
            LyricLine("a", 0),
            LyricLine("b", -1),
            LyricLine("c", 10_000)
        )
        assertEquals(
            listOf(0L, 5_000L, 10_000L),
            TimingResolver.resolve(lines, 20_000)
        )
    }

    @Test
    fun fillsLeadingAndTrailingLines() {
        val lines = listOf(
            LyricLine("a"),
            LyricLine("b", 10_000),
            LyricLine("c"),
            LyricLine("d")
        )
        val result = TimingResolver.resolve(lines, 30_000)
        assertEquals(10_000L, result[1])
        assertTrue(result[0] < result[1])
        assertTrue(result[2] > result[1])
        assertTrue(result[3] > result[2])
    }

    @Test
    fun distributesWhenNothingIsSynced() {
        val lines = List(4) { LyricLine("line $it") }
        val result = TimingResolver.resolve(lines, 60_000)
        assertEquals(4, result.size)
        assertTrue(result.first() >= 0L)
        assertTrue(result.zipWithNext().all { (a, b) -> b > a })
    }
}
