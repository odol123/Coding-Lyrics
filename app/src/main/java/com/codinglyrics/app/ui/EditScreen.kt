package com.codinglyrics.app.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.codinglyrics.app.lyrics.LyricsTokenizer
import com.codinglyrics.app.model.RenderStyle
import com.codinglyrics.app.render.SyntaxColors
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(state: UiState, vm: AppViewModel) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.setMedia(uri)
        }
    }

    LaunchedEffect(state.error) {
        val message = state.error
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            vm.clearError()
        }
    }

    LaunchedEffect(state.exportedName) {
        val name = state.exportedName
        if (name != null) {
            val suffix = if (state.exportedWithoutAudio) " (video only, no audio muxed)" else ""
            snackbarHostState.showSnackbar("Saved $name to Movies/CodingLyrics$suffix")
            vm.clearExportResult()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Coding Lyrics", fontWeight = FontWeight.SemiBold) }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    "Turn a song into a neon TypeScript music video. Everything renders on-device and exports to MP4.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item {
                OutlinedTextField(
                    value = state.project.title,
                    onValueChange = vm::setTitle,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Song title") },
                    placeholder = { Text("Midnight Drive") },
                    singleLine = true
                )
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Audio / video", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            state.project.mediaName ?: "No file selected",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (state.project.hasMedia) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (state.project.audioDurationMs > 0) {
                            Text(
                                LyricsTokenizer.formatTime(state.project.audioDurationMs),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { picker.launch(arrayOf("audio/*", "video/*")) }) {
                            Text(if (state.project.hasMedia) "Change file" else "Choose file")
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = state.lyricsDraft,
                    onValueChange = vm::setLyricsText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp),
                    label = { Text("Lyrics") },
                    placeholder = { Text("One phrase per line\nCity lights are running wild\nWe never learned to slow down") },
                    minLines = 8,
                    maxLines = 16,
                    textStyle = MaterialTheme.typography.bodyMedium
                )
            }

            item {
                SyncCard(state, vm)
            }

            if (state.project.lyrics.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Timeline", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "${state.syncedCount}/${state.project.lyrics.size} synced",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                itemsIndexed(
                    state.project.lyrics,
                    key = { index, _ -> index }
                ) { index, line ->
                    LyricRow(
                        index = index,
                        text = line.text,
                        startMs = line.startMs,
                        isNext = index == state.syncIndex,
                        onClick = { vm.seekToLine(index) }
                    )
                }
            }

            item {
                CodeCard(state)
            }

            item {
                StyleCard(state, vm)
            }

            item {
                Column(Modifier.fillMaxWidth()) {
                    Button(
                        onClick = vm::openPreview,
                        enabled = state.canPreview,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                    ) {
                        Text("Open Preview", fontWeight = FontWeight.SemiBold)
                    }
                    if (!state.canPreview) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (!state.project.hasMedia) {
                                "Pick an audio or video file to continue."
                            } else {
                                "Add at least one lyric line to continue."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncCard(state: UiState, vm: AppViewModel) {
    val duration = max(state.durationMs, 1L)
    val position = state.positionMs.coerceIn(0L, duration)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Sync lyrics", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Use Auto Sync to analyse the song on-device, or play it and tap the button for manual sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = vm::togglePlayback, enabled = state.project.hasMedia) {
                    Text(if (state.isPlaying) "Pause" else "Play")
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "${LyricsTokenizer.formatTime(position)} / ${LyricsTokenizer.formatTime(state.durationMs)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace
                )
            }

            Slider(
                value = position.toFloat(),
                onValueChange = { vm.seekTo(it.toLong()) },
                valueRange = 0f..duration.toFloat(),
                enabled = state.project.hasMedia
            )

            Button(
                onClick = vm::tapSync,
                enabled = state.project.hasMedia && state.syncIndex >= 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                Text(
                    when {
                        !state.project.hasMedia -> "Pick a file first"
                        state.syncIndex >= 0 -> "Tap to sync line ${state.syncIndex + 1}"
                        else -> "All lines synced"
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(Modifier.height(16.dp))
            Text("Automatic sync & trim", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Finds vocal phrases and onsets, then trims dead air from the export. No network is used.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            Button(
                onClick = vm::autoSync,
                enabled = state.canAutoSync,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Text(
                    when {
                        !state.project.hasMedia -> "Pick a file first"
                        state.isAnalyzing -> "Analysing…"
                        else -> "Auto Sync from Audio"
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (state.isAnalyzing) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(4.dp))
                Text(
                    state.analysisStatus ?: "Analysing audio…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            state.analysisSummary?.let { summary ->
                Spacer(Modifier.height(8.dp))
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Spacer(Modifier.height(8.dp))
            TrimToggle(
                title = "Trim intro / outro",
                subtitle = "Start the export at the first lyric and cut dead air",
                checked = state.trimIntroOutro,
                enabled = state.project.hasMedia,
                onCheckedChange = vm::setTrimIntroOutro
            )
            TrimToggle(
                title = "Remove long pauses",
                subtitle = "Cut silent gaps longer than 1.5 seconds",
                checked = state.removeLongGaps,
                enabled = state.project.hasMedia,
                onCheckedChange = vm::setRemoveLongGaps
            )

            state.trimSummary?.let { summary ->
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Text(
                "Fine offset: ${state.syncOffsetMs} ms",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = state.syncOffsetMs.toFloat(),
                onValueChange = { vm.setSyncOffset(it.toLong()) },
                valueRange = -3000f..3000f,
                enabled = state.project.hasMedia && state.syncedCount > 0
            )

            Row {
                TextButton(
                    onClick = vm::undoLastSync,
                    enabled = state.syncedCount > 0
                ) { Text("Undo") }
                TextButton(
                    onClick = vm::resetSync,
                    enabled = state.syncedCount > 0
                ) { Text("Reset") }
            }
        }
    }
}

@Composable
private fun StyleCard(state: UiState, vm: AppViewModel) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Visual style", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "TikTok Neon 2D is the flat, scrolling neon code look. " +
                    "3D Cinematic tilts the code in perspective.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.renderStyle == RenderStyle.TIKTOK_2D,
                    onClick = { vm.setRenderStyle(RenderStyle.TIKTOK_2D) },
                    label = { Text("TikTok Neon 2D") }
                )
                FilterChip(
                    selected = state.renderStyle == RenderStyle.CINEMATIC_3D,
                    onClick = { vm.setRenderStyle(RenderStyle.CINEMATIC_3D) },
                    label = { Text("3D Cinematic") }
                )
            }
        }
    }
}

@Composable
private fun TrimToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
private fun LyricRow(
    index: Int,
    text: String,
    startMs: Long,
    isNext: Boolean,
    onClick: () -> Unit
) {
    val synced = startMs >= 0
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = synced, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${index + 1}",
            modifier = Modifier.width(28.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(Modifier.weight(1f)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                if (synced) LyricsTokenizer.formatTime(startMs) else "not synced",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (synced) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (isNext) {
            Text(
                "NEXT",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun CodeCard(state: UiState) {
    val code = remember(state.project.title, state.project.lyrics, state.resolvedStarts) {
        val starts = if (state.resolvedStarts.size == state.project.lyrics.size) {
            state.resolvedStarts
        } else {
            List(state.project.lyrics.size) { 0L }
        }
        LyricsTokenizer.buildCode(state.project.title, state.project.lyrics, starts)
    }
    val annotated = remember(code) {
        buildAnnotatedString {
            code.forEachIndexed { lineIndex, line ->
                if (lineIndex > 0) append("\n")
                if (line.stanzaBreakBefore) append("\n")
                repeat(line.indent) { append("  ") }
                line.tokens.forEach { token ->
                    withStyle(SpanStyle(color = Color(token.color ?: SyntaxColors.of(token.kind)))) {
                        append(token.text)
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Text("Generated TypeScript", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF0A0D13))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant,
                    RoundedCornerShape(12.dp)
                )
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            Text(
                annotated,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = Color(0xFFD6DEEB)
            )
        }
    }
}
