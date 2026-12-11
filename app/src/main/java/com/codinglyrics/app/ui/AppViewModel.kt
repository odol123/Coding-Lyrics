package com.codinglyrics.app.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.codinglyrics.app.audio.AudioAnalysis
import com.codinglyrics.app.audio.AudioAnalyzer
import com.codinglyrics.app.audio.AudioPlayer
import com.codinglyrics.app.audio.TimeRange
import com.codinglyrics.app.audio.TrimPlan
import com.codinglyrics.app.audio.TrimPlanner
import com.codinglyrics.app.data.ProjectStore
import com.codinglyrics.app.export.VideoExporter
import com.codinglyrics.app.lyrics.AutoSync
import com.codinglyrics.app.lyrics.LyricsTokenizer
import com.codinglyrics.app.lyrics.TimingResolver
import com.codinglyrics.app.model.LyricLine
import com.codinglyrics.app.model.RenderStyle
import com.codinglyrics.app.model.SongProject
import com.codinglyrics.app.render.CodeLayout
import com.codinglyrics.app.render.CodeLayoutBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

enum class Screen { EDIT, PREVIEW }

data class UiState(
    val project: SongProject = SongProject(),
    val resolvedStarts: List<Long> = emptyList(),
    val lyricsDraft: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val screen: Screen = Screen.EDIT,
    val isExporting: Boolean = false,
    val exportProgress: Float = 0f,
    val exportedName: String? = null,
    val exportedWithoutAudio: Boolean = false,
    val isAnalyzing: Boolean = false,
    val analysisStatus: String? = null,
    val analysisSummary: String? = null,
    val analysis: AudioAnalysis? = null,
    val trimIntroOutro: Boolean = true,
    val removeLongGaps: Boolean = false,
    val trimPlan: TrimPlan? = null,
    val syncOffsetMs: Long = 0L,
    val renderStyle: RenderStyle = RenderStyle.TIKTOK_2D,
    val error: String? = null
) {
    val durationMs: Long get() = project.audioDurationMs
    val syncIndex: Int get() = project.lyrics.indexOfFirst { it.startMs < 0 }
    val syncedCount: Int get() = project.lyrics.count { it.startMs >= 0 }
    val canPreview: Boolean get() = project.hasLyrics && project.hasMedia
    val canExport: Boolean get() = project.hasLyrics
    val canAutoSync: Boolean get() = project.hasLyrics && project.hasMedia && !isAnalyzing
    val trimSummary: String? get() = trimPlan?.let { plan ->
        val cut = (plan.originalDurationMs - plan.trimmedDurationMs).coerceAtLeast(0L)
        "Export ${LyricsTokenizer.formatTime(plan.trimmedDurationMs)} " +
            "(${LyricsTokenizer.formatTime(cut)} cut)"
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val player = AudioPlayer()
    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()
    private var ticker: Job? = null
    private var analysisJob: Job? = null

    init {
        player.onCompletion = {
            _state.update { current ->
                current.copy(isPlaying = false, positionMs = current.durationMs)
            }
        }

        val saved = ProjectStore.load(application)
        if (saved != null) {
            _state.value = _state.value.copy(
                project = saved,
                lyricsDraft = saved.lyrics.joinToString("\n") { it.text },
                positionMs = 0L
            )
            saved.mediaUri?.let { raw ->
                val uri = Uri.parse(raw)
                if (player.load(application, uri)) {
                    val duration = player.durationMs
                    _state.update {
                        it.copy(project = it.project.copy(audioDurationMs = duration))
                    }
                }
            }
            refreshDerived(persist = false)
            rebuildTrimPlan()
        }
        startTicker()
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                val playing = player.isPlaying
                val position = player.positionMs
                _state.update { current ->
                    if (current.isPlaying != playing ||
                        (playing && abs(current.positionMs - position) >= 25)
                    ) {
                        current.copy(isPlaying = playing, positionMs = position)
                    } else {
                        current
                    }
                }
                delay(50L)
            }
        }
    }

    fun setTitle(title: String) {
        updateProject(_state.value.project.copy(title = title))
    }

    fun setLyricsText(text: String) {
        val previous = _state.value.project.lyrics
        val next = text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapIndexed { index, line ->
                LyricLine(line, previous.getOrNull(index)?.startMs ?: -1L)
            }
        _state.update { it.copy(lyricsDraft = text) }
        updateProject(_state.value.project.copy(lyrics = next))
    }

    fun setMedia(uri: Uri) {
        val app = getApplication<Application>()
        val name = queryDisplayName(uri)
        analysisJob?.cancel()
        player.pause()
        if (!player.load(app, uri)) {
            showError("Could not open that audio/video file.")
            return
        }
        val duration = player.durationMs
        updateProject(
            _state.value.project.copy(
                mediaUri = uri.toString(),
                mediaName = name ?: "audio",
                audioDurationMs = duration
            )
        )
        _state.update {
            it.copy(
                positionMs = 0L,
                isAnalyzing = false,
                analysisStatus = null,
                analysisSummary = null,
                analysis = null,
                trimPlan = null,
                syncOffsetMs = 0L
            )
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        getApplication<Application>().contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    fun togglePlayback() {
        if (player.isPlaying) {
            player.pause()
            _state.update { it.copy(isPlaying = false, positionMs = player.positionMs) }
        } else {
            if (_state.value.durationMs > 0 &&
                player.positionMs >= _state.value.durationMs - 150L
            ) {
                player.seekTo(0L)
            }
            player.play()
            _state.update { it.copy(isPlaying = true, positionMs = player.positionMs) }
        }
    }

    fun pause() {
        if (player.isPlaying) {
            player.pause()
        }
        _state.update { it.copy(isPlaying = false, positionMs = player.positionMs) }
    }

    fun seekTo(ms: Long) {
        player.seekTo(ms)
        _state.update { it.copy(positionMs = ms.coerceAtLeast(0L)) }
    }

    fun seekToLine(index: Int) {
        val line = _state.value.project.lyrics.getOrNull(index) ?: return
        if (line.startMs >= 0) seekTo(line.startMs)
    }

    fun tapSync() {
        val current = _state.value
        if (!current.project.hasMedia) {
            showError("Pick an audio or video file first.")
            return
        }
        val index = current.project.lyrics.indexOfFirst { it.startMs < 0 }
        if (index < 0) return
        val position = player.positionMs
        val previousStart = if (index > 0) current.project.lyrics[index - 1].startMs else -1L
        val minimum = if (previousStart >= 0) previousStart + 150L else 0L
        val start = max(position, minimum)
        val lyrics = current.project.lyrics.toMutableList()
        lyrics[index] = lyrics[index].copy(startMs = start)
        updateProject(current.project.copy(lyrics = lyrics))
    }

    fun undoLastSync() {
        val current = _state.value
        val index = current.project.lyrics.indexOfLast { it.startMs >= 0 }
        if (index < 0) return
        val lyrics = current.project.lyrics.toMutableList()
        lyrics[index] = lyrics[index].copy(startMs = -1L)
        updateProject(current.project.copy(lyrics = lyrics))
    }

    fun resetSync() {
        val current = _state.value
        updateProject(
            current.project.copy(lyrics = current.project.lyrics.map { it.copy(startMs = -1L) })
        )
    }

    fun autoSync() {
        val current = _state.value
        if (current.isAnalyzing) return
        if (!current.project.hasMedia) {
            showError("Pick an audio or video file first.")
            return
        }
        if (current.project.lyrics.isEmpty()) {
            showError("Add some lyrics first.")
            return
        }
        val uri = current.project.mediaUri?.let(Uri::parse) ?: return
        val app = getApplication<Application>()
        analysisJob?.cancel()
        pause()
        analysisJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isAnalyzing = true,
                    analysisStatus = "Analyzing audio…",
                    analysisSummary = null,
                    error = null
                )
            }
            try {
                val analysis = withContext(Dispatchers.Default) {
                    AudioAnalyzer.analyze(app, uri) { progress ->
                        _state.update {
                            it.copy(
                                analysisStatus =
                                    "Analyzing audio… ${(progress * 100).toInt()}%"
                            )
                        }
                    }
                }
                val latest = _state.value
                if (latest.project.mediaUri != uri.toString()) return@launch
                val starts = AutoSync.resolve(
                    latest.project.lyrics,
                    analysis,
                    latest.syncOffsetMs
                )
                val lyrics = latest.project.lyrics.mapIndexed { index, line ->
                    line.copy(startMs = starts.getOrElse(index) { line.startMs })
                }
                _state.update {
                    it.copy(
                        analysis = analysis,
                        isAnalyzing = false,
                        analysisStatus = null
                    )
                }
                updateProject(latest.project.copy(lyrics = lyrics))
                val plan = _state.value.trimPlan
                val trimText = plan?.let {
                    val cut = (it.originalDurationMs - it.trimmedDurationMs)
                        .coerceAtLeast(0L)
                    " Export ${LyricsTokenizer.formatTime(it.trimmedDurationMs)} " +
                        "(${LyricsTokenizer.formatTime(cut)} cut)."
                } ?: ""
                _state.update {
                    it.copy(
                        analysisSummary = "Auto-synced ${lyrics.size} lines from " +
                            "${analysis.onsets.size} audio onsets.$trimText"
                    )
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val latest = _state.value
                val fallback = TimingResolver.resolve(latest.project.lyrics, latest.durationMs)
                val lyrics = latest.project.lyrics.mapIndexed { index, line ->
                    line.copy(startMs = fallback.getOrElse(index) { line.startMs })
                }
                updateProject(latest.project.copy(lyrics = lyrics))
                _state.update {
                    it.copy(
                        isAnalyzing = false,
                        analysisStatus = null,
                        analysis = null,
                        trimPlan = null,
                        error = "Audio analysis failed; timestamps were spread evenly. " +
                            (t.message ?: "")
                    )
                }
            }
        }
    }

    fun setTrimIntroOutro(enabled: Boolean) {
        _state.update { it.copy(trimIntroOutro = enabled) }
        rebuildTrimPlan()
    }

    fun setRemoveLongGaps(enabled: Boolean) {
        _state.update { it.copy(removeLongGaps = enabled) }
        rebuildTrimPlan()
    }

    fun setRenderStyle(style: RenderStyle) {
        _state.update { it.copy(renderStyle = style) }
    }

    fun setSyncOffset(ms: Long) {
        val current = _state.value
        val delta = ms - current.syncOffsetMs
        if (delta == 0L) return
        val lyrics = current.project.lyrics.map { line ->
            if (line.startMs >= 0L) {
                line.copy(startMs = (line.startMs + delta).coerceAtLeast(0L))
            } else {
                line
            }
        }
        _state.update { it.copy(syncOffsetMs = ms) }
        updateProject(current.project.copy(lyrics = lyrics))
    }

    fun openPreview() {
        if (!_state.value.canPreview) {
            showError("Add lyrics and pick an audio/video file first.")
            return
        }
        _state.update {
            it.copy(
                screen = Screen.PREVIEW,
                exportedName = null,
                exportedWithoutAudio = false,
                error = null
            )
        }
    }

    fun closePreview() {
        pause()
        _state.update { it.copy(screen = Screen.EDIT) }
    }

    fun buildLayout(): CodeLayout {
        val current = _state.value
        val starts = current.resolvedStarts.ifEmpty {
            TimingResolver.resolve(current.project.lyrics, current.durationMs)
        }
        return CodeLayoutBuilder.build(current.project, starts)
    }

    fun export() {
        val current = _state.value
        if (current.isExporting) return
        if (!current.canExport) {
            showError("Add some lyrics first.")
            return
        }
        val layout = buildLayout()
        val project = current.project
        pause()
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isExporting = true,
                    exportProgress = 0f,
                    exportedName = null,
                    exportedWithoutAudio = false,
                    error = null
                )
            }
            try {
                val result = withContext(Dispatchers.Default) {
                    VideoExporter(getApplication()).export(
                        project,
                        layout,
                        current.trimPlan,
                        current.renderStyle
                    ) { progress ->
                        _state.update { it.copy(exportProgress = progress) }
                    }
                }
                _state.update {
                    it.copy(
                        isExporting = false,
                        exportProgress = 1f,
                        exportedName = result.displayName,
                        exportedWithoutAudio = project.hasMedia && !result.audioIncluded
                    )
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.update {
                    it.copy(
                        isExporting = false,
                        exportProgress = 0f,
                        error = t.message ?: "Export failed."
                    )
                }
            }
        }
    }

    fun showError(message: String) {
        _state.update { it.copy(error = message) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun clearExportResult() {
        _state.update { it.copy(exportedName = null, exportedWithoutAudio = false) }
    }

    private fun updateProject(project: SongProject) {
        _state.update { it.copy(project = project) }
        refreshDerived(persist = true)
        rebuildTrimPlan()
    }

    private fun rebuildTrimPlan() {
        val current = _state.value
        if (current.project.lyrics.isEmpty()) {
            _state.update { it.copy(trimPlan = null) }
            return
        }
        val starts = current.resolvedStarts.ifEmpty {
            TimingResolver.resolve(current.project.lyrics, current.durationMs)
        }
        val firstStart = starts.filter { it >= 0L }.minOrNull() ?: -1L
        val layout = CodeLayoutBuilder.build(current.project, starts)
        val videoEnd = (layout.endMs + 2_600L).coerceIn(2_000L, 10 * 60_000L)
        val analysis = current.analysis
        val plan = if (analysis != null) {
            TrimPlanner.build(
                analysis = analysis,
                firstLyricStartMs = firstStart,
                videoEndMs = videoEnd,
                trimIntroOutro = current.trimIntroOutro,
                removeLongGaps = current.removeLongGaps
            )
        } else if (current.trimIntroOutro && firstStart >= 0L) {
            val start = (firstStart - 500L).coerceIn(0L, videoEnd)
            if (start > 0L) {
                TrimPlan(listOf(TimeRange(start, videoEnd)), videoEnd)
            } else {
                null
            }
        } else {
            null
        }
        _state.update { it.copy(trimPlan = plan) }
    }

    private fun refreshDerived(persist: Boolean) {
        val current = _state.value
        val duration = if (current.project.audioDurationMs > 0) {
            current.project.audioDurationMs
        } else {
            90_000L
        }
        val resolved = TimingResolver.resolve(current.project.lyrics, duration)
        _state.update { it.copy(resolvedStarts = resolved) }
        if (persist) {
            ProjectStore.save(getApplication(), _state.value.project)
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        analysisJob?.cancel()
        player.release()
        super.onCleared()
    }
}
