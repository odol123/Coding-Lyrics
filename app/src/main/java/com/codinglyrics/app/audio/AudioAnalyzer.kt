package com.codinglyrics.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class AudioSegment(val startMs: Long, val endMs: Long)

data class AudioAnalysis(
    val durationMs: Long,
    val activeStartMs: Long,
    val activeEndMs: Long,
    val segments: List<AudioSegment>,
    val silences: List<TimeRange>,
    val onsets: List<Long>
)

/**
 * Decodes the audio track and builds a cheap energy/onset map. This is not
 * speech recognition: it finds phrases, loudness changes and silence, which is
 * enough to place lyric lines at musically meaningful moments.
 */
object AudioAnalyzer {

    private const val FRAME_MS = 50L

    suspend fun analyze(
        context: Context,
        uri: Uri,
        onProgress: (Float) -> Unit = {}
    ): AudioAnalysis {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                throw IOException("No audio track found")
            }
            extractor.selectTrack(trackIndex)
            val audioFormat = format
            val mime = audioFormat.getString(MediaFormat.KEY_MIME)
                ?: throw IOException("Audio track has no MIME type")
            val sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                .coerceAtLeast(8_000)
            val inputChannels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                .coerceIn(1, 8)
            val durationUs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }
            runCatching {
                audioFormat.setInteger(
                    MediaFormat.KEY_PCM_ENCODING,
                    AudioFormat.ENCODING_PCM_16BIT
                )
            }

            val dec = MediaCodec.createDecoderByType(mime)
            decoder = dec
            dec.configure(audioFormat, null, null, 0)
            dec.start()

            val info = MediaCodec.BufferInfo()
            var frameSamples = (sampleRate * inputChannels * FRAME_MS / 1000L)
                .toInt()
                .coerceAtLeast(1)
            val rms = ArrayList<Float>(1024)
            var frameSum = 0.0
            var frameCount = 0
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputDone = false
            var outputDone = false
            var idle = 0
            var lastProgress = -1f

            fun addSample(sample: Float) {
                frameSum += sample * sample
                frameCount++
                if (frameCount >= frameSamples) {
                    rms += sqrt(frameSum / frameCount).toFloat()
                    frameSum = 0.0
                    frameCount = 0
                }
            }

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inputIndex = dec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val buffer = dec.getInputBuffer(inputIndex)
                        if (buffer == null) {
                            dec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(buffer, 0)
                            val sampleTime = extractor.sampleTime
                            if (size < 0 || sampleTime < 0) {
                                dec.queueInputBuffer(
                                    inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(inputIndex, 0, size, sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outputIndex = dec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        idle = 0
                        val out = dec.outputFormat
                        if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = out.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        val outRate = if (out.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else {
                            sampleRate
                        }
                        val outChannels = if (out.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else {
                            inputChannels
                        }
                        frameSamples = (outRate * outChannels * FRAME_MS / 1000L)
                            .toInt()
                            .coerceAtLeast(1)
                    }
                    outputIndex >= 0 -> {
                        idle = 0
                        if (info.size > 0) {
                            val buffer = dec.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val slice = buffer.duplicate()
                                slice.position(info.offset)
                                slice.limit(info.offset + info.size)
                                slice.order(ByteOrder.LITTLE_ENDIAN)
                                when (pcmEncoding) {
                                    AudioFormat.ENCODING_PCM_FLOAT -> {
                                        val floats = slice.asFloatBuffer()
                                        while (floats.hasRemaining()) {
                                            addSample(floats.get().coerceIn(-1f, 1f))
                                        }
                                    }
                                    AudioFormat.ENCODING_PCM_8BIT -> {
                                        while (slice.hasRemaining()) {
                                            addSample(
                                                ((slice.get().toInt() and 0xFF) - 128) / 128f
                                            )
                                        }
                                    }
                                    else -> {
                                        val shorts = slice.asShortBuffer()
                                        while (shorts.hasRemaining()) {
                                            addSample(shorts.get() / 32_768f)
                                        }
                                    }
                                }
                            }
                        }
                        dec.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                        if (durationUs > 0) {
                            val progress = (info.presentationTimeUs.toFloat() / durationUs)
                                .coerceIn(0f, 1f)
                            if (progress - lastProgress >= 0.02f) {
                                lastProgress = progress
                                onProgress(progress)
                            }
                        }
                    }
                    else -> {
                        if (inputDone) {
                            idle++
                            if (idle > 1_000) {
                                throw IOException("Audio analysis stalled")
                            }
                        }
                    }
                }
            }

            if (frameCount > 0) {
                rms += sqrt(frameSum / frameCount).toFloat()
            }
            if (rms.isEmpty()) throw IOException("No audio samples decoded")

            val durationMs = if (durationUs > 0) {
                (durationUs / 1000L).coerceAtLeast(rms.size * FRAME_MS)
            } else {
                rms.size * FRAME_MS
            }
            return analyzeRms(rms, durationMs)
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            extractor.release()
        }
    }

    private fun analyzeRms(rms: List<Float>, durationMs: Long): AudioAnalysis {
        val values = rms.toFloatArray()
        val sorted = values.sortedArray()
        val noise = percentile(sorted, 0.10f)
        val peak = percentile(sorted, 0.95f)
        val threshold = max(0.004f, noise + (peak - noise) * 0.12f)
        val active = BooleanArray(values.size) { values[it] > threshold }

        val minActiveFrames = (200L / FRAME_MS).toInt().coerceAtLeast(1)
        val minSilenceFrames = (350L / FRAME_MS).toInt().coerceAtLeast(1)

        var i = 0
        while (i < active.size) {
            if (!active[i]) {
                i++
                continue
            }
            var j = i
            while (j < active.size && active[j]) j++
            if (j - i < minActiveFrames) {
                for (k in i until j) active[k] = false
            }
            i = j
        }

        i = 0
        while (i < active.size) {
            if (active[i]) {
                i++
                continue
            }
            var j = i
            while (j < active.size && !active[j]) j++
            if (i > 0 && j < active.size && j - i < minSilenceFrames) {
                for (k in i until j) active[k] = true
            }
            i = j
        }

        val segments = ArrayList<AudioSegment>()
        i = 0
        while (i < active.size) {
            if (!active[i]) {
                i++
                continue
            }
            var j = i
            while (j < active.size && active[j]) j++
            val start = i * FRAME_MS
            val end = min(durationMs, j * FRAME_MS)
            if (end - start >= 200L) segments += AudioSegment(start, end)
            i = j
        }

        if (segments.isEmpty()) {
            return AudioAnalysis(
                durationMs = durationMs,
                activeStartMs = 0L,
                activeEndMs = durationMs,
                segments = listOf(AudioSegment(0L, durationMs)),
                silences = emptyList(),
                onsets = listOf(0L)
            )
        }

        val silences = ArrayList<TimeRange>()
        if (segments.first().startMs > 300L) {
            silences += TimeRange(0L, segments.first().startMs)
        }
        for (k in 0 until segments.size - 1) {
            val a = segments[k].endMs
            val b = segments[k + 1].startMs
            if (b - a >= 300L) silences += TimeRange(a, b)
        }
        if (durationMs - segments.last().endMs >= 300L) {
            silences += TimeRange(segments.last().endMs, durationMs)
        }

        val onsets = sortedSetOf<Long>()
        segments.forEach { onsets += it.startMs }
        for (frame in 1 until values.size) {
            if (!active[frame]) continue
            val rising = !active[frame - 1] ||
                values[frame] > values[frame - 1] * 1.7f + 0.008f
            if (!rising) continue
            val time = frame * FRAME_MS
            if (onsets.none { abs(it - time) < 250L }) {
                onsets += time
            }
        }

        return AudioAnalysis(
            durationMs = durationMs,
            activeStartMs = segments.first().startMs,
            activeEndMs = segments.last().endMs,
            segments = segments,
            silences = silences,
            onsets = onsets.toList()
        )
    }

    private fun percentile(sorted: FloatArray, fraction: Float): Float {
        if (sorted.isEmpty()) return 0f
        val index = ((sorted.size - 1) * fraction).toInt().coerceIn(0, sorted.size - 1)
        return sorted[index]
    }
}
