package com.codinglyrics.app.model

/** One lyric line. [startMs] is -1 until the user taps a timestamp for it. */
data class LyricLine(
    val text: String,
    val startMs: Long = -1L
)

/** Everything the renderer/exporter needs, persisted as JSON. */
data class SongProject(
    val title: String = "",
    val lyrics: List<LyricLine> = emptyList(),
    val mediaUri: String? = null,
    val mediaName: String? = null,
    val audioDurationMs: Long = 0L
) {
    val hasMedia: Boolean get() = mediaUri != null
    val hasLyrics: Boolean get() = lyrics.any { it.text.isNotBlank() }
}

enum class TokenKind {
    KEYWORD,
    FUNCTION,
    STRING,
    NUMBER,
    COMMENT,
    PUNCTUATION,
    PLAIN,
    IDENTIFIER
}

/** Visual treatment used by both the preview and the exported video. */
enum class RenderStyle {
    TIKTOK_2D,
    CINEMATIC_3D
}

/** [color] overrides the palette color when a token needs its own neon hue. */
data class Token(val text: String, val kind: TokenKind, val color: Int? = null)
