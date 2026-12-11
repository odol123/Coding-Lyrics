package com.codinglyrics.app.data

import android.content.Context
import com.codinglyrics.app.model.LyricLine
import com.codinglyrics.app.model.SongProject
import org.json.JSONArray
import org.json.JSONObject

/** Saves the current project so a half-synced song survives process death. */
object ProjectStore {

    private const val FILE_NAME = "coding_lyrics_project.json"

    fun save(context: Context, project: SongProject) {
        runCatching {
            val root = JSONObject().apply {
                put("title", project.title)
                put("mediaUri", project.mediaUri ?: JSONObject.NULL)
                put("mediaName", project.mediaName ?: JSONObject.NULL)
                put("audioDurationMs", project.audioDurationMs)
                put("lyrics", JSONArray().apply {
                    project.lyrics.forEach { line ->
                        put(JSONObject().apply {
                            put("text", line.text)
                            put("startMs", line.startMs)
                        })
                    }
                })
            }
            context.openFileOutput(FILE_NAME, Context.MODE_PRIVATE).use { out ->
                out.write(root.toString().toByteArray())
            }
        }
    }

    fun load(context: Context): SongProject? {
        return runCatching {
            val file = context.getFileStreamPath(FILE_NAME)
            if (!file.exists()) return null
            val root = JSONObject(file.readText())
            val lyricsJson = root.optJSONArray("lyrics") ?: JSONArray()
            val lyrics = ArrayList<LyricLine>(lyricsJson.length())
            for (i in 0 until lyricsJson.length()) {
                val item = lyricsJson.getJSONObject(i)
                lyrics += LyricLine(
                    text = item.optString("text"),
                    startMs = item.optLong("startMs", -1L)
                )
            }
            SongProject(
                title = root.optString("title"),
                lyrics = lyrics,
                mediaUri = root.optString("mediaUri").takeIf { it.isNotBlank() && it != "null" },
                mediaName = root.optString("mediaName").takeIf { it.isNotBlank() && it != "null" },
                audioDurationMs = root.optLong("audioDurationMs", 0L)
            )
        }.getOrNull()
    }
}
