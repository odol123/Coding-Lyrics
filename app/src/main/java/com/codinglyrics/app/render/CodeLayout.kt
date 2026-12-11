package com.codinglyrics.app.render

import com.codinglyrics.app.lyrics.LyricsTokenizer
import com.codinglyrics.app.lyrics.TokenLine
import com.codinglyrics.app.model.SongProject
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class StyledChar(val ch: Char, val color: Int)

data class VisualLine(
    val chars: List<StyledChar>,
    val startMs: Long,
    val durationMs: Long,
    val lyricIndex: Int
) {
    val endMs: Long get() = startMs + durationMs
}

data class CursorPosition(
    val x: Float,
    val y: Float,
    val lineIndex: Int,
    val col: Int
)

data class RecentGlyph(
    val ch: Char,
    val x: Float,
    val y: Float,
    val alpha: Float
)

/**
 * A visual layout of the generated TypeScript. Each visual line carries the
 * audio-time window during which its characters are typed.
 */
class CodeLayout(
    val lines: List<VisualLine>,
    val uniqueChars: Set<Char>
) {
    val endMs: Long = lines.maxOfOrNull { it.endMs } ?: 0L
    val maxColumns: Int = lines.maxOfOrNull { it.chars.size } ?: 1
    val codeWidth: Float = maxColumns * CHAR_WIDTH
    val codeHeight: Float = lines.size * LINE_HEIGHT

    fun typedCountAt(lineIndex: Int, timeMs: Long): Int {
        val line = lines.getOrNull(lineIndex) ?: return 0
        if (timeMs <= line.startMs) return 0
        if (line.durationMs <= 0) return line.chars.size
        if (timeMs >= line.endMs) return line.chars.size
        val fraction = (timeMs - line.startMs).toFloat() / line.durationMs
        return (fraction * line.chars.size).toInt().coerceIn(0, line.chars.size)
    }

    fun typedCounts(timeMs: Long): IntArray = IntArray(lines.size) { typedCountAt(it, timeMs) }

    fun cursorAt(timeMs: Long): CursorPosition {
        if (lines.isEmpty()) return CursorPosition(0f, 0f, 0, 0)
        var active = 0
        for (i in lines.indices) {
            if (lines[i].startMs <= timeMs) active = i
        }
        val line = lines[active]
        val col = typedCountAt(active, timeMs).coerceIn(0, line.chars.size)
        return CursorPosition(
            x = col * CHAR_WIDTH,
            y = -(active + 0.5f) * LINE_HEIGHT,
            lineIndex = active,
            col = col
        )
    }

    /** Characters typed in the last [windowMs] so they can glow white and decay. */
    fun recentGlyphs(timeMs: Long, windowMs: Long = 550L): List<RecentGlyph> {
        val out = ArrayList<RecentGlyph>(64)
        for (lineIndex in lines.indices) {
            val line = lines[lineIndex]
            if (timeMs < line.startMs) continue
            val typed = typedCountAt(lineIndex, timeMs)
            if (typed == 0) continue
            val charDuration = line.durationMs.toFloat() / line.chars.size
            val lookBack = ceil(windowMs / charDuration).toInt().coerceAtLeast(1)
            val from = max(0, typed - lookBack)
            for (j in from until typed) {
                val ch = line.chars[j].ch
                if (ch.isWhitespace()) continue
                val typedAt = line.startMs + ((j + 1) * charDuration).toLong()
                val age = timeMs - typedAt
                if (age < 0 || age > windowMs) continue
                val alpha = 1f - age.toFloat() / windowMs
                out += RecentGlyph(
                    ch = ch,
                    x = j * CHAR_WIDTH,
                    y = -(lineIndex + 0.5f) * LINE_HEIGHT,
                    alpha = alpha
                )
            }
        }
        return out
    }

    companion object {
        // Matches GlyphAtlas.CELL_W / CELL_H so glyphs keep their aspect ratio.
        const val CHAR_WIDTH = 48f / 88f
        const val LINE_HEIGHT = 1f
        const val MAX_COLUMNS = 34
    }
}

object CodeLayoutBuilder {

    fun build(project: SongProject, starts: List<Long>): CodeLayout {
        val code = LyricsTokenizer.buildCode(project.title, project.lyrics, starts)
        val visual = mutableListOf<VisualLine>()

        val firstStart = starts.firstOrNull() ?: 0L
        val headerWindow = (firstStart * 0.35).toLong().coerceIn(150L, 700L)
        val headerLines = code.dropLast(1).filter { it.lyricIndex < 0 }
        val headerChars = headerLines.sumOf { lineLength(it) }.coerceAtLeast(1)
        var headerCursor = 0L
        headerLines.forEach { tokenLine ->
            val length = lineLength(tokenLine)
            val duration = max(70L, headerWindow * length / headerChars)
            visual += wrap(tokenLine, headerCursor, duration)
            headerCursor += duration
        }

        code.filter { it.lyricIndex >= 0 }.forEach { tokenLine ->
            val index = tokenLine.lyricIndex
            val start = starts.getOrElse(index) { 0L }
            val nextStart = starts.getOrNull(index + 1) ?: (start + 3_000L)
            val gap = (nextStart - start).coerceAtLeast(300L)
            val length = lineLength(tokenLine)
            val desired = (length * 34L).coerceIn(500L, 2_300L)
            val window = min(desired, (gap * 0.88).toLong()).coerceAtLeast(220L)
            visual += wrap(tokenLine, start, window)
        }

        val footer = code.last()
        val footerStart = (visual.maxOfOrNull { it.endMs } ?: 0L) + 260L
        visual += wrap(footer, footerStart, 380L)

        val chars = LinkedHashSet<Char>()
        visual.forEach { line -> line.chars.forEach { chars += it.ch } }
        chars += ' '
        chars += '?'
        chars += '\u2588' // solid block used for the cursor
        return CodeLayout(visual, chars)
    }

    private fun lineLength(line: TokenLine): Int =
        line.indent * 4 + line.tokens.sumOf { it.text.length }

    private fun wrap(tokenLine: TokenLine, startMs: Long, durationMs: Long): List<VisualLine> {
        val indent = "    ".repeat(tokenLine.indent)
        val indentChars = indent.map { StyledChar(it, SyntaxColors.PLAIN) }
        val body = ArrayList<StyledChar>(64)
        tokenLine.tokens.forEach { token ->
            val color = SyntaxColors.of(token.kind)
            token.text.forEach { body += StyledChar(it, color) }
        }

        val all = ArrayList<StyledChar>(indentChars.size + body.size)
        all += indentChars
        all += body

        val chunks = ArrayList<List<StyledChar>>()
        if (all.size <= CodeLayout.MAX_COLUMNS) {
            chunks += all
        } else {
            var offset = 0
            var first = true
            while (offset < all.size) {
                val prefix = if (first) emptyList() else "    ".map { StyledChar(it, SyntaxColors.PLAIN) }
                val take = CodeLayout.MAX_COLUMNS - prefix.size
                val end = min(all.size, offset + take)
                chunks += prefix + all.subList(offset, end)
                offset = end
                first = false
            }
        }

        val totalChars = chunks.sumOf { it.size }.coerceAtLeast(1)
        var elapsed = 0L
        return chunks.map { chunk ->
            val chunkDuration = max(60L, durationMs * chunk.size / totalChars)
            val line = VisualLine(
                chars = chunk,
                startMs = startMs + elapsed,
                durationMs = chunkDuration,
                lyricIndex = tokenLine.lyricIndex
            )
            elapsed += chunkDuration
            line
        }
    }
}
