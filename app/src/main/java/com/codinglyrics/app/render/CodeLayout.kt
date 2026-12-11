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
        var active = -1
        for (i in lines.indices) {
            if (lines[i].startMs <= timeMs && lines[i].chars.isNotEmpty()) active = i
        }
        if (active < 0) {
            active = lines.indexOfFirst { it.chars.isNotEmpty() }.coerceAtLeast(0)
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
        const val CHAR_WIDTH = 44f / 100f
        const val LINE_HEIGHT = 1f
        const val MAX_COLUMNS = 34
    }
}

object CodeLayoutBuilder {

    private const val INDENT = "  "
    private const val CHAR_MS = 90L

    fun build(project: SongProject, starts: List<Long>): CodeLayout {
        val code = LyricsTokenizer.buildCode(project.title, project.lyrics, starts)
        val visual = mutableListOf<VisualLine>()

        val headerLines = code.dropLast(1).filter { it.lyricIndex < 0 }
        val headerChars = headerLines.sumOf { lineLength(it) }.coerceAtLeast(1)
        val headerWindow = (headerChars * CHAR_MS).coerceIn(450L, 1_800L)
        var cursor = 0L
        headerLines.forEach { tokenLine ->
            val length = lineLength(tokenLine)
            val duration = max(70L, headerWindow * length / headerChars)
            val wrapped = wrap(tokenLine, cursor, duration)
            visual += wrapped
            cursor += wrapped.sumOf { it.durationMs }
        }
        var lastEnd = cursor

        val groups = code.filter { it.lyricIndex >= 0 }.groupBy { it.lyricIndex }
        groups.forEach { (index, group) ->
            val audioStart = starts.getOrElse(index) { 0L }
            val nextStart = starts.getOrNull(index + 1) ?: (audioStart + 3_000L)
            val gap = (nextStart - audioStart).coerceAtLeast(300L)
            val totalLength = group.sumOf { lineLength(it) }.coerceAtLeast(1)
            val desired = (totalLength * CHAR_MS).coerceIn(500L, 2_800L)
            val window = min(desired, (gap * 0.9f).toLong()).coerceAtLeast(300L)
            val start = max(audioStart, lastEnd + 60L)
            if (group.first().stanzaBreakBefore) {
                visual += VisualLine(emptyList(), start, 0L, -2)
            }

            var groupCursor = start
            var remaining = window
            group.forEachIndexed { i, tokenLine ->
                val length = lineLength(tokenLine)
                val duration = if (i == group.lastIndex) {
                    remaining.coerceAtLeast(80L)
                } else {
                    max(80L, window * length / totalLength)
                }
                val wrapped = wrap(tokenLine, groupCursor, duration)
                visual += wrapped
                val actual = wrapped.sumOf { it.durationMs }
                groupCursor += actual
                remaining -= actual
                lastEnd = groupCursor
            }
        }

        val footer = code.last()
        val footerStart = lastEnd + 260L
        visual += wrap(footer, footerStart, 380L)

        val chars = LinkedHashSet<Char>()
        visual.forEach { line -> line.chars.forEach { chars += it.ch } }
        chars += ' '
        chars += '?'
        chars += '\u2588' // solid block used for the cursor
        return CodeLayout(visual, chars)
    }

    private fun lineLength(line: TokenLine): Int =
        line.indent * INDENT.length + line.tokens.sumOf { it.text.length }

    private fun wrap(tokenLine: TokenLine, startMs: Long, durationMs: Long): List<VisualLine> {
        val indent = INDENT.repeat(tokenLine.indent)
        val indentChars = indent.map { StyledChar(it, SyntaxColors.PLAIN) }
        val body = ArrayList<StyledChar>(64)
        tokenLine.tokens.forEach { token ->
            val color = token.color ?: SyntaxColors.of(token.kind)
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
                val prefix = if (first) {
                    emptyList()
                } else {
                    INDENT.map { StyledChar(it, SyntaxColors.PLAIN) }
                }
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
