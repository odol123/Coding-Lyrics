package com.codinglyrics.app.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class TrimPlanTest {

    private val plan = TrimPlan(
        keepRanges = listOf(
            TimeRange(1_000L, 2_000L),
            TimeRange(3_000L, 4_000L)
        ),
        originalDurationMs = 5_000L
    )

    @Test
    fun mapsOriginalToTrimmed() {
        assertEquals(0L, plan.toTrimmed(1_000L))
        assertEquals(500L, plan.toTrimmed(1_500L))
        assertEquals(1_000L, plan.toTrimmed(2_500L))
        assertEquals(1_500L, plan.toTrimmed(3_500L))
        assertEquals(2_000L, plan.toTrimmed(5_000L))
    }

    @Test
    fun mapsTrimmedToOriginal() {
        assertEquals(1_000L, plan.toOriginal(0L))
        assertEquals(1_500L, plan.toOriginal(500L))
        assertEquals(3_000L, plan.toOriginal(1_000L))
        assertEquals(3_500L, plan.toOriginal(1_500L))
    }

    @Test
    fun clipsToVideoEnd() {
        val clipped = plan.clipTo(3_500L)
        assertEquals(
            listOf(TimeRange(1_000L, 2_000L), TimeRange(3_000L, 3_500L)),
            clipped.keepRanges
        )
        assertEquals(1_500L, clipped.trimmedDurationMs)
    }

    @Test
    fun fullPlanIsIdentity() {
        val full = TrimPlan.full(10_000L)
        assertEquals(10_000L, full.trimmedDurationMs)
        assertEquals(4_000L, full.toOriginal(4_000L))
        assertEquals(4_000L, full.toTrimmed(4_000L))
    }
}
