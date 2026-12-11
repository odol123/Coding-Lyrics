package com.codinglyrics.app.render

import com.codinglyrics.app.model.LyricLine
import com.codinglyrics.app.model.SongProject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeLayoutTest {

    private fun project(vararg lines: LyricLine) = SongProject(
        title = "Test Song",
        lyrics = lines.toList()
    )

    @Test
    fun wrapsLongLyricsAndTypesEveryLine() {
        val layout = CodeLayoutBuilder.build(
            project(LyricLine("x".repeat(90), 0L)),
            listOf(0L)
        )

        assertTrue("expected wrapped lines", layout.lines.size >= 5)
        assertTrue(layout.lines.all { it.chars.size <= CodeLayout.MAX_COLUMNS })

        val counts = layout.typedCounts(60_000)
        assertEquals(layout.lines.size, counts.size)
        assertTrue(counts.all { it > 0 })
    }

    @Test
    fun cursorTracksTypingProgress() {
        val layout = CodeLayoutBuilder.build(
            project(
                LyricLine("first line", 1_000),
                LyricLine("second line", 8_000)
            ),
            listOf(1_000L, 8_000L)
        )

        val early = layout.cursorAt(1_000)
        val late = layout.cursorAt(60_000)

        assertTrue(late.lineIndex > early.lineIndex)
        assertEquals(layout.lines.last().chars.size, late.col)
    }

    @Test
    fun typesOuterAndInnerLinesSequentially() {
        val layout = CodeLayoutBuilder.build(
            SongProject(
                title = "Dewi",
                lyrics = listOf(LyricLine("letihmu"), LyricLine("kecilmu"))
            ),
            listOf(1_000L, 5_000L)
        )

        assertEquals(7, layout.lines.size)
        assertEquals(-1, layout.lines.first().lyricIndex)
        assertEquals(0, layout.lines[1].lyricIndex)
        assertEquals(0, layout.lines[2].lyricIndex)
        assertEquals(-2, layout.lines[3].lyricIndex)
        assertTrue(layout.lines[3].chars.isEmpty())
        assertEquals(1, layout.lines[4].lyricIndex)
        assertEquals(1, layout.lines[5].lyricIndex)
        assertEquals(-1, layout.lines.last().lyricIndex)
        assertTrue(layout.lines[2].startMs >= layout.lines[1].endMs)
        assertTrue(layout.lines[5].startMs >= layout.lines[4].endMs)
    }

    @Test
    fun recentGlyphsGlowOnlyNearTypedCharacters() {
        val layout = CodeLayoutBuilder.build(
            project(LyricLine("glowing characters", 1_000)),
            listOf(1_000L)
        )

        assertTrue(layout.recentGlyphs(1_200).isNotEmpty())
        assertTrue(layout.recentGlyphs(60_000).isEmpty())
        assertTrue(layout.uniqueChars.contains('\u2588'))
    }
}
