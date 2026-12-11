package com.codinglyrics.app.render

import android.content.Context
import android.graphics.Typeface

/** Loads the bundled offline code font, falling back to the platform monospace. */
object AppFont {
    fun load(context: Context): Typeface = runCatching {
        Typeface.createFromAsset(
            context.applicationContext.assets,
            "fonts/JetBrainsMono-Bold.ttf"
        )
    }.getOrElse {
        Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
}
