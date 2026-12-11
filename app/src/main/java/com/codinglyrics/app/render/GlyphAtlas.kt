package com.codinglyrics.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import kotlin.math.ceil

/**
 * A runtime-generated monospace glyph atlas. Generating it from the actual
 * lyrics means any Unicode character the device font can draw is supported,
 * with no bundled font and no network access.
 */
class GlyphAtlas private constructor(
    val bitmap: Bitmap,
    val cols: Int,
    private val indices: Map<Char, Int>
) {
    val width: Int = bitmap.width
    val height: Int = bitmap.height

    fun uvRect(ch: Char): FloatArray {
        val index = indices[ch] ?: indices['?'] ?: 0
        val col = index % cols
        val row = index / cols
        val u0 = (col * CELL_W).toFloat() / width
        val v0 = (row * CELL_H).toFloat() / height
        val u1 = ((col + 1) * CELL_W).toFloat() / width
        val v1 = ((row + 1) * CELL_H).toFloat() / height
        return floatArrayOf(u0, v0, u1, v1)
    }

    fun has(ch: Char): Boolean = indices.containsKey(ch)

    companion object {
        const val CELL_W = 44
        const val CELL_H = 100
        private const val ATLAS_WIDTH = 1024
        private const val COLUMNS = ATLAS_WIDTH / CELL_W
        private const val MAX_ROWS = 32
        private const val TEXT_SIZE = 72f
        const val BLOCK_CHAR = '\u2588'

        fun build(
            characters: Collection<Char>,
            customTypeface: Typeface? = null
        ): GlyphAtlas {
            val unique = LinkedHashSet<Char>()
            unique += BLOCK_CHAR
            unique += ' '
            unique += '?'
            characters.forEach { ch ->
                if (ch != '\n' && ch != '\t' && ch != '\r') unique += ch
            }

            val capacity = COLUMNS * MAX_ROWS
            val list = unique.take(capacity)
            val rows = ceil(list.size.toFloat() / COLUMNS).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(
                ATLAS_WIDTH,
                rows * CELL_H,
                Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.TRANSPARENT)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = customTypeface
                    ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.LEFT
            }
            val bounds = Rect()
            val indices = HashMap<Char, Int>(list.size * 2)

            for ((index, ch) in list.withIndex()) {
                indices[ch] = index
                val col = index % COLUMNS
                val row = index / COLUMNS
                val left = (col * CELL_W).toFloat()
                val top = (row * CELL_H).toFloat()

                if (ch == BLOCK_CHAR) {
                    paint.style = Paint.Style.FILL
                    canvas.drawRect(
                        left + 3f,
                        top + 6f,
                        left + CELL_W - 3f,
                        top + CELL_H - 6f,
                        paint
                    )
                    continue
                }

                val text = ch.toString()
                paint.textSize = TEXT_SIZE
                var width = paint.measureText(text)
                if (width > CELL_W - 4f && width > 0f) {
                    paint.textSize = TEXT_SIZE * (CELL_W - 4f) / width
                    width = paint.measureText(text)
                }
                paint.getTextBounds(text, 0, text.length, bounds)
                val x = left + (CELL_W - width) / 2f
                val baseline = top + CELL_H / 2f - (bounds.top + bounds.bottom) / 2f
                canvas.drawText(text, x, baseline, paint)
            }

            return GlyphAtlas(bitmap, COLUMNS, indices)
        }
    }
}
