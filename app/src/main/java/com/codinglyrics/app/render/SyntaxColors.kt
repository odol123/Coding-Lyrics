package com.codinglyrics.app.render

import android.graphics.Color
import com.codinglyrics.app.model.TokenKind

/** Palette used both by the Compose code preview and the GL renderer. */
object SyntaxColors {
    const val BACKGROUND = 0xFF000000.toInt()

    const val KEYWORD = 0xFFC792EA.toInt()
    const val FUNCTION = 0xFF82AAFF.toInt()
    const val STRING = 0xFFC3E88D.toInt()
    const val NUMBER = 0xFFF78C6C.toInt()
    const val COMMENT = 0xFF5A6478.toInt()
    const val PUNCTUATION = 0xFF89DDFF.toInt()
    const val PLAIN = 0xFFD6DEEB.toInt()
    const val IDENTIFIER = 0xFFFFCB6B.toInt()

    fun of(kind: TokenKind): Int = when (kind) {
        TokenKind.KEYWORD -> KEYWORD
        TokenKind.FUNCTION -> FUNCTION
        TokenKind.STRING -> STRING
        TokenKind.NUMBER -> NUMBER
        TokenKind.COMMENT -> COMMENT
        TokenKind.PUNCTUATION -> PUNCTUATION
        TokenKind.PLAIN -> PLAIN
        TokenKind.IDENTIFIER -> IDENTIFIER
    }

    /** Slightly brighten a color for glow tinting without leaving the palette. */
    fun brighten(color: Int, amount: Float = 0.25f): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * amount).toInt()
        val g = (Color.green(color) + (255 - Color.green(color)) * amount).toInt()
        val b = (Color.blue(color) + (255 - Color.blue(color)) * amount).toInt()
        return Color.rgb(r, g, b)
    }
}
