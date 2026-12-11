package com.codinglyrics.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrimPlannerTest {

    private fun analysis(silences: List<TimeRange>) = AudioAnalysis(
        durationMs = 30_000L,
        activeStartMs = 5_000L,
        activeEndMs = 25_000L,
        segments = listOf(
            AudioSegment(5_000L, 15_000L),
            AudioSegment(20_000L, 25_000L)
        ),
        silences = silences,
        onsets = listOf(5_000L, 20_000L)
    )

    @Test
    fun trimsIntroAtFirstLyric() {
        val plan = TrimPlanner.build(
            analysis = analysis(emptyList()),
            firstLyricStartMs = 6_000L,
            videoEndMs = 30_000L,
            trimIntroOutro = true,
            removeLongGaps = false
        )
        assertNotNull(plan)
        assertEquals(listOf(TimeRange(5_500L, 30_000L)), plan!!.keepRanges)
        assertEquals(24_500L, plan.trimmedDurationMs)
    }

    @Test
    fun removesLongGap() {
        val plan = TrimPlanner.build(
            analysis = analysis(
                listOf(TimeRange(0L, 5_000L), TimeRange(15_000L, 20_000L))
            ),
            firstLyricStartMs = 6_000L,
            videoEndMs = 30_000L,
            trimIntroOutro = true,
            removeLongGaps = true
        )
        assertNotNull(plan)
        assertEquals(
            listOf(TimeRange(5_500L, 15_300L), TimeRange(19_700L, 30_000L)),
            plan!!.keepRanges
        )
    }

    @Test
    fun noOptionsReturnsNull() {
        assertNull(
            TrimPlanner.build(
                analysis = analysis(emptyList()),
                firstLyricStartMs = 6_000L,
                videoEndMs = 30_000L,
                trimIntroOutro = false,
                removeLongGaps = false
            )
        )
    }
}
