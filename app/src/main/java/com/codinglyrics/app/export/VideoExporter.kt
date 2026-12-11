package com.codinglyrics.app.export

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.codinglyrics.app.audio.TrimPlan
import com.codinglyrics.app.model.RenderStyle
import com.codinglyrics.app.model.SongProject
import com.codinglyrics.app.render.AppFont
import com.codinglyrics.app.render.CodeLayout
import com.codinglyrics.app.render.CodeRenderer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renders the 3D scene straight into a MediaCodec H.264 input Surface, muxes
 * decoded -> faded -> re-encoded audio, and publishes the MP4 to Movies/.
 * Everything runs on-device with platform codecs; no network and no SDK keys.
 */
class VideoExporter(private val context: Context) {

    data class Result(
        val uri: Uri,
        val displayName: String,
        val audioIncluded: Boolean
    )

    private data class EncodedSample(val data: ByteArray, val ptsUs: Long, val flags: Int)
    private data class EncodedAudio(val format: MediaFormat, val samples: List<EncodedSample>)
    private data class PcmChunk(val data: ByteArray, val ptsUs: Long)

    suspend fun export(
        project: SongProject,
        layout: CodeLayout,
        trimPlan: TrimPlan? = null,
        renderStyle: RenderStyle = RenderStyle.TIKTOK_2D,
        onProgress: (Float) -> Unit
    ): Result {
        val originalDurationMs = computeDuration(layout)
        val plan = (trimPlan ?: TrimPlan.full(originalDurationMs))
            .clipTo(originalDurationMs)
            .let { if (it.keepRanges.isEmpty()) TrimPlan.full(originalDurationMs) else it }
        val durationMs = plan.trimmedDurationMs.coerceIn(1_000L, 10 * 60_000L)
        val temp = File(context.cacheDir, "coding_lyrics_${System.currentTimeMillis()}.mp4")
        val mediaUri = project.mediaUri?.let { Uri.parse(it) }

        var muxer: MediaMuxer? = null
        var encoder: MediaCodec? = null
        var egl: EglEnv? = null
        var muxerStarted = false
        var audioIncluded = false

        try {
            onProgress(0.02f)
            val audio = if (mediaUri != null) {
                encodeAudio(mediaUri, plan, durationMs) { fraction ->
                    onProgress(0.02f + fraction * 0.13f)
                }
            } else {
                null
            }
            audioIncluded = audio != null
            onProgress(0.15f)

            val output = MediaMuxer(temp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = output

            val videoFormat = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                VIDEO_WIDTH,
                VIDEO_HEIGHT
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = codec
            codec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = codec.createInputSurface()
            codec.start()

            val eglEnv = EglEnv()
            egl = eglEnv
            eglEnv.init()
            eglEnv.createWindowSurface(inputSurface)

            val renderer = CodeRenderer(AppFont.load(context))
            renderer.setFlatMode(renderStyle == RenderStyle.TIKTOK_2D)
            renderer.fixedDelta = 1f / FRAME_RATE
            renderer.setLayout(layout)
            renderer.onSurfaceCreated()
            renderer.onSurfaceChanged(VIDEO_WIDTH, VIDEO_HEIGHT)

            val bufferInfo = MediaCodec.BufferInfo()
            val pendingVideo = ArrayList<EncodedSample>()
            var videoTrack = -1
            var audioTrack = -1
            var audioIndex = 0

            fun writeAudioUpTo(ptsUs: Long) {
                val audioData = audio ?: return
                if (audioTrack < 0) return
                while (audioIndex < audioData.samples.size &&
                    audioData.samples[audioIndex].ptsUs <= ptsUs
                ) {
                    val sample = audioData.samples[audioIndex]
                    val buffer = ByteBuffer.wrap(sample.data)
                    bufferInfo.set(0, sample.data.size, sample.ptsUs, 0)
                    output.writeSampleData(audioTrack, buffer, bufferInfo)
                    audioIndex++
                }
            }

            fun writeVideoSample(sample: EncodedSample) {
                writeAudioUpTo(sample.ptsUs)
                val buffer = ByteBuffer.wrap(sample.data)
                bufferInfo.set(
                    0,
                    sample.data.size,
                    sample.ptsUs,
                    sample.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                )
                output.writeSampleData(videoTrack, buffer, bufferInfo)
            }

            fun startMuxer(format: MediaFormat) {
                if (muxerStarted) return
                videoTrack = output.addTrack(format)
                audio?.let { audioData ->
                    audioTrack = output.addTrack(audioData.format)
                }
                output.start()
                muxerStarted = true
                pendingVideo.forEach { writeVideoSample(it) }
                pendingVideo.clear()
            }

            fun drainVideo(endOfStream: Boolean) {
                var idle = 0
                val timeoutUs = if (endOfStream) 10_000L else 0L
                while (true) {
                    val index = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        startMuxer(codec.outputFormat)
                        idle = 0
                    } else if (index >= 0) {
                        idle = 0
                        if (bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            val buffer = codec.getOutputBuffer(index)
                            if (buffer != null) {
                                val data = ByteArray(bufferInfo.size)
                                buffer.position(bufferInfo.offset)
                                buffer.limit(bufferInfo.offset + bufferInfo.size)
                                buffer.get(data)
                                val sample = EncodedSample(
                                    data,
                                    bufferInfo.presentationTimeUs,
                                    bufferInfo.flags
                                )
                                if (muxerStarted) writeVideoSample(sample)
                                else pendingVideo.add(sample)
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            return
                        }
                    } else {
                        if (!endOfStream) return
                        idle++
                        if (idle > 500) return
                    }
                }
            }

            val totalFrames = ((durationMs * FRAME_RATE + 999L) / 1000L).toInt()
                .coerceAtLeast(1)
            for (frame in 0 until totalFrames) {
                currentCoroutineContext().ensureActive()
                val trimmedMs = frame * 1000L / FRAME_RATE
                val originalMs = plan.toOriginal(trimmedMs)
                renderer.setTime(originalMs)
                renderer.drawFrame()
                eglEnv.setPresentationTime(trimmedMs * 1_000_000L)
                if (!eglEnv.swapBuffers()) {
                    throw IOException("EGL swapBuffers failed")
                }
                drainVideo(false)
                if (frame % 4 == 0) {
                    onProgress(0.15f + 0.82f * frame / totalFrames)
                }
            }

            codec.signalEndOfInputStream()
            drainVideo(true)
            writeAudioUpTo(Long.MAX_VALUE)
            onProgress(0.99f)

            if (!muxerStarted) {
                throw IOException("Video encoder produced no muxable output")
            }
            output.stop()
            output.release()
            muxer = null
        } catch (t: Throwable) {
            temp.delete()
            throw t
        } finally {
            egl?.release()
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }

        onProgress(1f)
        return publish(temp, project, audioIncluded)
    }

    private fun computeDuration(layout: CodeLayout): Long {
        // Enough tail for the camera to finish its end-of-song zoom-out.
        return (layout.endMs + 2_600L).coerceIn(2_000L, 10 * 60_000L)
    }

    // ---------------------------------------------------------------- audio

    private suspend fun encodeAudio(
        uri: Uri,
        plan: TrimPlan,
        outputDurationMs: Long,
        onProgress: (Float) -> Unit
    ): EncodedAudio? {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    inputFormat = format
                    break
                }
            }
            if (trackIndex < 0 || inputFormat == null) return null
            extractor.selectTrack(trackIndex)
            val audioFormat = inputFormat

            val mime = audioFormat.getString(MediaFormat.KEY_MIME)
                ?: return null
            val sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                .coerceAtLeast(8_000)
            val channels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                .coerceIn(1, 2)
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

            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder = enc
            val encoderFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                channels
            ).apply {
                setInteger(
                    MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC
                )
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768)
            }
            enc.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()

            val info = MediaCodec.BufferInfo()
            val pcmQueue = ArrayDeque<PcmChunk>()
            val samples = ArrayList<EncodedSample>()
            var outputFormat: MediaFormat? = null
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var decoderInputDone = false
            var decoderOutputDone = false
            var encoderInputDone = false
            var encoderOutputDone = false
            var encoderEosQueued = false
            var idle = 0
            var lastProgress = -1f
            var lastPcmPtsUs = -1L
            val maxOriginalPtsUs = plan.keepRanges.lastOrNull()?.endMs?.times(1000L) ?: 0L
            val outputPtsUs = outputDurationMs * 1000L
            if (maxOriginalPtsUs <= 0L) return null
            val bytesPerSecond = sampleRate.toLong() * channels * 2L
            val bytesPerFrame = (channels * 2).coerceAtLeast(2)

            while (!encoderOutputDone) {
                currentCoroutineContext().ensureActive()
                var worked = false

                if (!decoderInputDone) {
                    val inputIndex = dec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        worked = true
                        val buffer = dec.getInputBuffer(inputIndex)
                        if (buffer == null) {
                            dec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            decoderInputDone = true
                        } else {
                            val size = extractor.readSampleData(buffer, 0)
                            val sampleTime = extractor.sampleTime
                            if (size < 0 || sampleTime < 0 || sampleTime > maxOriginalPtsUs) {
                                dec.queueInputBuffer(
                                    inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                decoderInputDone = true
                            } else {
                                dec.queueInputBuffer(
                                    inputIndex, 0, size, sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                if (!decoderOutputDone) {
                    val outputIndex = dec.dequeueOutputBuffer(info, 0L)
                    if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        worked = true
                        val format = dec.outputFormat
                        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    } else if (outputIndex >= 0) {
                        worked = true
                        if (info.size > 0 && info.presentationTimeUs <= maxOriginalPtsUs) {
                            val buffer = dec.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val pcm = toPcm16(buffer, info.offset, info.size, pcmEncoding)
                                val chunks = splitPcmByPlan(
                                    pcm,
                                    info.presentationTimeUs,
                                    bytesPerSecond,
                                    bytesPerFrame,
                                    plan
                                )
                                for (chunk in chunks) {
                                    val pts = if (chunk.ptsUs <= lastPcmPtsUs) {
                                        lastPcmPtsUs + 1L
                                    } else {
                                        chunk.ptsUs
                                    }
                                    lastPcmPtsUs = pts
                                    applyFade(chunk.data, pts, outputPtsUs)
                                    pcmQueue.addLast(PcmChunk(chunk.data, pts))
                                }
                                val progress =
                                    (info.presentationTimeUs.toFloat() / maxOriginalPtsUs)
                                        .coerceIn(0f, 1f)
                                if (progress - lastProgress >= 0.02f) {
                                    lastProgress = progress
                                    onProgress(progress)
                                }
                            }
                        }
                        dec.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            decoderOutputDone = true
                        }
                    }
                }

                while (!encoderInputDone && pcmQueue.isNotEmpty()) {
                    val inputIndex = enc.dequeueInputBuffer(0L)
                    if (inputIndex < 0) break
                    worked = true
                    val chunk = pcmQueue.removeFirst()
                    val buffer = enc.getInputBuffer(inputIndex)
                    if (buffer != null) {
                        buffer.clear()
                        buffer.put(chunk.data)
                        enc.queueInputBuffer(inputIndex, 0, chunk.data.size, chunk.ptsUs, 0)
                    } else {
                        enc.queueInputBuffer(inputIndex, 0, 0, chunk.ptsUs, 0)
                    }
                }

                if (!encoderInputDone && decoderOutputDone && pcmQueue.isEmpty() &&
                    !encoderEosQueued
                ) {
                    val inputIndex = enc.dequeueInputBuffer(0L)
                    if (inputIndex >= 0) {
                        enc.queueInputBuffer(
                            inputIndex, 0, 0, outputPtsUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        encoderEosQueued = true
                        encoderInputDone = true
                        worked = true
                    }
                }

                while (true) {
                    val outputIndex = enc.dequeueOutputBuffer(info, 0L)
                    if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outputFormat = enc.outputFormat
                        worked = true
                    } else if (outputIndex >= 0) {
                        worked = true
                        if (info.size > 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        ) {
                            val buffer = enc.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val data = ByteArray(info.size)
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                buffer.get(data)
                                samples.add(EncodedSample(data, info.presentationTimeUs, 0))
                            }
                        }
                        enc.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            encoderOutputDone = true
                            break
                        }
                    } else {
                        break
                    }
                }

                if (!worked) {
                    idle++
                    if (idle > 3_000) {
                        throw IOException("Audio transcode stalled")
                    }
                    Thread.sleep(2L)
                } else {
                    idle = 0
                }
            }

            val format = outputFormat ?: return null
            if (samples.isEmpty()) return null
            return EncodedAudio(format, samples)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            return null
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            extractor.release()
        }
    }

    private fun toPcm16(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        encoding: Int
    ): ByteArray {
        val slice = buffer.duplicate()
        slice.position(offset)
        slice.limit(offset + size)
        slice.order(ByteOrder.LITTLE_ENDIAN)

        return when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val frames = size / 4
                val out = ByteArray(frames * 2)
                val floats = slice.asFloatBuffer()
                for (i in 0 until frames) {
                    val value = (floats.get(i).coerceIn(-1f, 1f) * 32_767f).toInt()
                    out[i * 2] = (value and 0xFF).toByte()
                    out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
                }
                out
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                val out = ByteArray(size * 2)
                slice.position(offset)
                for (i in 0 until size) {
                    val value = ((slice.get().toInt() and 0xFF) - 128) * 256
                    out[i * 2] = (value and 0xFF).toByte()
                    out[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
                }
                out
            }
            else -> {
                val evenSize = size - (size % 2)
                val out = ByteArray(evenSize)
                slice.get(out, 0, evenSize)
                out
            }
        }
    }

    private fun splitPcmByPlan(
        pcm: ByteArray,
        originalPtsUs: Long,
        bytesPerSecond: Long,
        bytesPerFrame: Int,
        plan: TrimPlan
    ): List<PcmChunk> {
        if (pcm.isEmpty() || bytesPerSecond <= 0L) return emptyList()
        val chunkEndUs = originalPtsUs + pcm.size * 1_000_000L / bytesPerSecond
        val result = ArrayList<PcmChunk>()
        for (range in plan.keepRanges) {
            val rangeStartUs = range.startMs * 1000L
            val rangeEndUs = range.endMs * 1000L
            val startUs = maxOf(originalPtsUs, rangeStartUs)
            val endUs = minOf(chunkEndUs, rangeEndUs)
            if (endUs <= startUs) continue

            var byteStart = ((startUs - originalPtsUs) * bytesPerSecond / 1_000_000L)
                .toInt()
                .coerceIn(0, pcm.size)
            byteStart -= byteStart % bytesPerFrame
            var byteEnd = ((endUs - originalPtsUs) * bytesPerSecond / 1_000_000L)
                .toInt()
                .coerceIn(byteStart, pcm.size)
            byteEnd -= byteEnd % bytesPerFrame
            if (byteEnd <= byteStart) continue

            val subOriginalUs = originalPtsUs + byteStart * 1_000_000L / bytesPerSecond
            val newPtsUs = (plan.toTrimmed(subOriginalUs / 1000L) * 1000L)
                .coerceAtLeast(0L)

            var offset = byteStart
            while (offset < byteEnd) {
                val end = minOf(byteEnd, offset + MAX_PCM_CHUNK_BYTES)
                val alignedEnd = end - (end - byteStart) % bytesPerFrame
                if (alignedEnd <= offset) break
                val chunkPts = newPtsUs +
                    (offset - byteStart) * 1_000_000L / bytesPerSecond
                result += PcmChunk(pcm.copyOfRange(offset, alignedEnd), chunkPts)
                offset = alignedEnd
            }
        }
        return result
    }

    private fun applyFade(pcm: ByteArray, ptsUs: Long, totalUs: Long) {
        val fadeInUs = 1_200_000L
        val fadeOutUs = 2_200_000L
        val gain = when {
            ptsUs < fadeInUs -> ptsUs.toFloat() / fadeInUs
            ptsUs > totalUs - fadeOutUs ->
                ((totalUs - ptsUs).toFloat() / fadeOutUs).coerceIn(0f, 1f)
            else -> 1f
        }
        if (gain >= 0.999f || pcm.isEmpty()) return

        val samples = pcm.size / 2
        val shorts = ShortArray(samples)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
        for (i in shorts.indices) {
            shorts[i] = (shorts[i] * gain).toInt().coerceIn(-32_768, 32_767).toShort()
        }
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(shorts)
    }

    // -------------------------------------------------------------- publish

    private fun publish(temp: File, project: SongProject, audioIncluded: Boolean): Result {
        val base = project.title.trim().ifBlank { "coding_lyrics" }
        val safe = base.replace(Regex("[^A-Za-z0-9 _-]"), "")
            .trim()
            .replace(' ', '_')
            .ifBlank { "coding_lyrics" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "${safe}_$stamp.mp4"
        val resolver = context.contentResolver

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/CodingLyrics"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create MediaStore entry")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    temp.inputStream().use { input -> input.copyTo(output) }
                } ?: throw IOException("Could not open MediaStore output")
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            temp.delete()
            return Result(uri, displayName, audioIncluded)
        }

        @Suppress("DEPRECATION")
        val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
        val directory = File(movies, "CodingLyrics")
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create Movies/CodingLyrics")
        }
        val destination = File(directory, displayName)
        temp.inputStream().use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        temp.delete()
        MediaScannerConnection.scanFile(
            context,
            arrayOf(destination.absolutePath),
            arrayOf("video/mp4"),
            null
        )
        return Result(Uri.fromFile(destination), displayName, audioIncluded)
    }

    companion object {
        const val VIDEO_WIDTH = 720
        const val VIDEO_HEIGHT = 1280
        const val FRAME_RATE = 24
        private const val MAX_PCM_CHUNK_BYTES = 4_096
    }
}
