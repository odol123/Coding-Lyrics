package com.codinglyrics.app.lyrics

import com.codinglyrics.app.model.LyricLine
import com.codinglyrics.app.model.Token
import com.codinglyrics.app.model.TokenKind
import java.util.Locale

data class TokenLine(
    val tokens: List<Token>,
    val indent: Int,
    val lyricIndex: Int
)

/**
 * Turns plain lyrics into a stylized TypeScript source file:
 *
 * ```
 * async function midnightDrive() {
 *   await sing("city lights are running wild", 4200); // 0:04.20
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
            tokens = listOf(Token("// $name.ts", TokenKind.COMMENT)),
            indent = 0,
            lyricIndex = -1
        )
        lines += TokenLine(
            tokens = listOf(
                Token("async", TokenKind.KEYWORD),
                Token(" ", TokenKind.PLAIN),
                Token("function", TokenKind.KEYWORD),
                Token(" ", TokenKind.PLAIN),
                Token(name, TokenKind.FUNCTION),
                Token("() {", TokenKind.PUNCTUATION)
            ),
            indent = 0,
            lyricIndex = -1
        )

        lyrics.forEachIndexed { index, line ->
            val start = starts.getOrElse(index) { 0L }
            val safeText = line.text.trim()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
            lines += TokenLine(
                tokens = listOf(
                    Token("await", TokenKind.KEYWORD),
                    Token(" ", TokenKind.PLAIN),
                    Token("sing", TokenKind.FUNCTION),
                    Token("(", TokenKind.PUNCTUATION),
                    Token("\"$safeText\"", TokenKind.STRING),
                    Token(", ", TokenKind.PUNCTUATION),
                    Token(start.toString(), TokenKind.NUMBER),
                    Token(");", TokenKind.PUNCTUATION),
                    Token(" ", TokenKind.PLAIN),
                    Token("// ${formatTime(start)}", TokenKind.COMMENT)
                ),
                indent = 1,
                lyricIndex = index
            )
        }

        lines += TokenLine(
            tokens = listOf(Token("}", TokenKind.PUNCTUATION)),
            indent = 0,
            lyricIndex = -1
        )
        return lines
    }

    fun typescript(title: String, lyrics: List<LyricLine>, starts: List<Long>): String =
        buildCode(title, lyrics, starts).joinToString("\n") { line ->
            "    ".repeat(line.indent) + line.tokens.joinToString("") { it.text }
        }

    fun formatTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val minutes = safe / 60_000
        val seconds = (safe % 60_000) / 1000
        val centis = (safe % 1000) / 10
        return String.format(Locale.US, "%d:%02d.%02d", minutes, seconds, centis)
    }
}
