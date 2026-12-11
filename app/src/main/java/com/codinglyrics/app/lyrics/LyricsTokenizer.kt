package com.codinglyrics.app.lyrics

import com.codinglyrics.app.model.LyricLine
import com.codinglyrics.app.model.Token
import com.codinglyrics.app.model.TokenKind
import com.codinglyrics.app.render.SyntaxColors
import java.util.Locale

data class TokenLine(
    val tokens: List<Token>,
    val indent: Int,
    val lyricIndex: Int,
    val stanzaBreakBefore: Boolean = false
)

/**
 * Turns plain lyrics into the poetic TypeScript source used by the TikTok-style
 * code video:
 *
 * ```
 * async function dewi() {
 *   dewi.rebahkan(
 *     semua("letihmu"));
 *   padamkan(
 *     api("kecilmu"));
 *   return indah(
 *     arti("hidup ini"));
 * }
 * ```
 */
object LyricsTokenizer {

    fun identifier(title: String): String {
        val words = title.trim()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
        if (words.isEmpty()) return "untitledSong"
        val camel = buildString {
            words.forEachIndexed { index, word ->
                val lower = word.lowercase(Locale.ROOT)
                if (index == 0) append(lower)
                else append(lower.replaceFirstChar { it.uppercase(Locale.ROOT) })
            }
        }
        val safe = camel.filter { it.isLetterOrDigit() || it == '_' }
        if (safe.isEmpty()) return "untitledSong"
        return if (safe.first().isDigit()) "song$safe" else safe
    }

    fun buildCode(
        title: String,
        lyrics: List<LyricLine>,
        starts: List<Long>
    ): List<TokenLine> {
        val name = identifier(title)
        val lines = mutableListOf<TokenLine>()

        lines += TokenLine(
            tokens = listOf(
                Token("async", TokenKind.KEYWORD, SyntaxColors.NEON_KEYWORD),
                Token(" ", TokenKind.PLAIN),
                Token("function", TokenKind.KEYWORD, SyntaxColors.NEON_KEYWORD),
                Token(" ", TokenKind.PLAIN),
                Token(name, TokenKind.FUNCTION, SyntaxColors.NEON_FUNCTION),
                Token("() {", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
            ),
            indent = 0,
            lyricIndex = -1
        )

        lyrics.forEachIndexed { index, line ->
            val safeText = line.text.trim()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
            val pattern = if (index == lyrics.lastIndex) 7 else index % 7
            val stanza = index > 0 && (pattern == 4 || pattern == 6 || pattern == 7)
            val (outer, inner) = wrapper(name, safeText, pattern)
            lines += TokenLine(
                outer,
                indent = 1,
                lyricIndex = index,
                stanzaBreakBefore = stanza
            )
            lines += TokenLine(inner, indent = 2, lyricIndex = index)
        }

        lines += TokenLine(
            tokens = listOf(
                Token("}", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
            ),
            indent = 0,
            lyricIndex = -1
        )
        return lines
    }

    private fun wrapper(
        name: String,
        text: String,
        pattern: Int
    ): Pair<List<Token>, List<Token>> {
        val open = Token("(", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
        val dot = Token(".", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
        val closeOne = Token(");", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
        val closeTwo = Token("));", TokenKind.PUNCTUATION, SyntaxColors.NEON_PUNCTUATION)
        val string = Token("\"$text\"", TokenKind.STRING, SyntaxColors.NEON_STRING)

        fun fn(value: String, color: Int) = Token(value, TokenKind.FUNCTION, color)
        fun id(value: String, color: Int) = Token(value, TokenKind.IDENTIFIER, color)

        val outer = when (pattern) {
            0 -> listOf(
                fn(name, SyntaxColors.NEON_FUNCTION), dot,
                fn("rebahkan", SyntaxColors.NEON_ORANGE), open
            )
            1 -> listOf(fn("padamkan", SyntaxColors.NEON_BLUE), open)
            2 -> listOf(
                id("sejenak", SyntaxColors.NEON_PINK), dot,
                fn("lelap", SyntaxColors.NEON_CYAN), open
            )
            3 -> listOf(
                id("hingga", SyntaxColors.NEON_GREEN), dot,
                fn("pagi", SyntaxColors.NEON_CYAN), open
            )
            4 -> listOf(
                fn(name, SyntaxColors.NEON_FUNCTION), dot,
                fn("akanTiba", SyntaxColors.NEON_BLUE), open
            )
            5 -> listOf(
                id("hitam", SyntaxColors.NEON_PINK), dot,
                fn("rambutmu", SyntaxColors.NEON_BLUE), open
            )
            6 -> listOf(
                id("biar", SyntaxColors.NEON_PINK), dot,
                fn("perlahan", SyntaxColors.NEON_CYAN), open
            )
            else -> listOf(
                Token("return", TokenKind.KEYWORD, SyntaxColors.NEON_KEYWORD),
                Token(" ", TokenKind.PLAIN),
                fn("indah", SyntaxColors.NEON_CYAN), open
            )
        }

        val inner = when (pattern) {
            0 -> listOf(
                fn("semua", SyntaxColors.NEON_YELLOW), open, string, closeTwo
            )
            1 -> listOf(
                fn("api", SyntaxColors.NEON_ORANGE), open, string, closeTwo
            )
            2 -> listOf(
                fn("dalam", SyntaxColors.NEON_CYAN), open, string, closeTwo
            )
            3, 4, 5 -> listOf(string, closeOne)
            6 -> listOf(
                fn("waktu", SyntaxColors.NEON_BLUE), open, string, closeTwo
            )
            else -> listOf(
                fn("arti", SyntaxColors.NEON_GREEN), open, string, closeTwo
            )
        }
        return outer to inner
    }

    fun typescript(title: String, lyrics: List<LyricLine>, starts: List<Long>): String =
        buildCode(title, lyrics, starts).joinToString("\n") { line ->
            val gap = if (line.stanzaBreakBefore) "\n" else ""
            gap + "  ".repeat(line.indent) + line.tokens.joinToString("") { it.text }
        }

    fun formatTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val minutes = safe / 60_000
        val seconds = (safe % 60_000) / 1000
        val centis = (safe % 1000) / 10
        return String.format(Locale.US, "%d:%02d.%02d", minutes, seconds, centis)
    }
}
