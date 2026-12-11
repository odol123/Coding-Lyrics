package com.codinglyrics.app.lyrics

import com.codinglyrics.app.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTokenizerTest {

    @Test
    fun identifierIsCamelCased() {
        assertEquals("midnightDrive", LyricsTokenizer.identifier("Midnight Drive!"))
        assertEquals("song2Am", LyricsTokenizer.identifier("2 AM"))
        assertEquals("untitledSong", LyricsTokenizer.identifier("!!!"))
    }

    @Test
    fun codeUsesAsyncFunctionAndSingCalls() {
        val code = LyricsTokenizer.typescript(
            "Midnight Drive",
            listOf(
                LyricLine("city lights", 4_200),
                LyricLine("we never slow down", 9_000)
            ),
            listOf(4_200, 9_000)
        )

        assertTrue(code.startsWith("// midnightDrive.ts"))
        assertTrue(code.contains("async function midnightDrive() {"))
        assertTrue(code.contains("await sing(\"city lights\", 4200); // 0:04.20"))
        assertTrue(code.trimEnd().endsWith("}"))
    }

    @Test
    fun escapesQuotesAndBackslashesInLyrics() {
        val code = LyricsTokenizer.typescript(
            "Quotes",
            listOf(LyricLine("say \"hi\" to C:\\temp", 0)),
            listOf(0)
        )
        assertTrue(code.contains("say \\\"hi\\\" to C:\\\\temp"))
    }
}
