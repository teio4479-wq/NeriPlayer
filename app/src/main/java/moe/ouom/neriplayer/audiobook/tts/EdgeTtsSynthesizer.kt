package moe.ouom.neriplayer.audiobook.tts

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 * Modified for local audiobook import and AI TTS playback.
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 */

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.audiobook.audio.AudioSegmentMerger
import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCatalog
import moe.ouom.neriplayer.audiobook.schema.EdgeVoicePreset
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class EdgeTtsSynthesizer(
    private val httpClient: OkHttpClient
) : TtsSynthesizer {
    private data class EdgeChunkAudio(
        val mp3Bytes: ByteArray,
        val boundaries: List<EdgeBoundaryMark>,
        val durationMs: Long
    )

    override suspend fun synthesizeChapter(
        chapterTitle: String,
        paragraphs: List<String>,
        settings: AudiobookTtsSettings,
        outputDir: File,
        fileBaseName: String,
        onProgress: (Float) -> Unit
    ): SynthesizedAudioChapter = withContext(Dispatchers.IO) {
        val preset = EdgeVoiceCatalog.findByPresetOrVoiceId(settings.edgePresetId, settings.edgeVoiceId)
        val hasTitle = chapterTitle.isNotBlank()
        val bodyParagraphs = if (hasTitle) paragraphs else emptyList()
        val chunks = buildList {
            if (hasTitle) {
                addAll(LrcTimelineBuilder.splitIntoSynthesisChunks(listOf(chapterTitle), maxCharsPerChunk = 580))
                addAll(LrcTimelineBuilder.splitIntoSynthesisChunks(bodyParagraphs, maxCharsPerChunk = 580))
            } else {
                addAll(LrcTimelineBuilder.splitIntoSynthesisChunks(paragraphs, maxCharsPerChunk = 580))
            }
        }
        if (chunks.isEmpty()) {
            throw TtsSynthesisException("章节正文为空")
        }
        outputDir.mkdirs()
        val semaphore = Semaphore(2)
        val completed = AtomicInteger(0)
        val chunkResults = coroutineScope {
            chunks.mapIndexed { index, chunk ->
                async {
                    semaphore.withPermit {
                        val rawResult = synthesizeChunkWithRetry(chunk.combinedText, settings, preset)
                        val tempFile = File(outputDir, "${fileBaseName}_seg_$index.mp3")
                        tempFile.writeBytes(rawResult.mp3Bytes)
                        val durMs = AudioSegmentMerger.probeDurationMs(tempFile, fallbackBitrateKbps = 48)
                            .coerceAtLeast(300L)
                        tempFile.delete()
                        val doneCount = completed.incrementAndGet()
                        onProgress(doneCount.toFloat() / chunks.size.toFloat())
                        rawResult.copy(durationMs = durMs)
                    }
                }
            }.awaitAll()
        }

        val mp3Segments = mutableListOf<ByteArray>()
        val timedLines = mutableListOf<TimedTextLine>()
        var elapsedMs = 0L
        chunks.forEachIndexed { index, chunk ->
            val chunkResult = chunkResults[index]
            mp3Segments += chunkResult.mp3Bytes
            timedLines += alignChunkLines(chunk.lines, elapsedMs, chunkResult.durationMs, chunkResult.boundaries)
            elapsedMs += chunkResult.durationMs
            if (settings.storytellingPauseEnabled && index < chunks.lastIndex) {
                val pauseTargetMs = if (hasTitle && index == 0) {
                    maxOf(preset.paragraphPauseMs + 72, 504)
                } else {
                    preset.paragraphPauseMs
                }
                val silenceBytes = AudioSegmentMerger.buildSilenceMp324k48kMono(pauseTargetMs)
                if (silenceBytes.isNotEmpty()) {
                    mp3Segments += silenceBytes
                    elapsedMs += (silenceBytes.size / 144) * 24L
                }
            }
        }

        val finalFile = File(outputDir, "$fileBaseName.mp3")
        AudioSegmentMerger.mergeMp3Segments(mp3Segments, finalFile)
        val totalDurationMs = AudioSegmentMerger.probeDurationMs(finalFile, fallbackBitrateKbps = 48)
            .coerceAtLeast(elapsedMs)
        val lrcText = LrcTimelineBuilder.buildFromTimedLines(timedLines)
        SynthesizedAudioChapter(
            audioFile = finalFile,
            mimeType = "audio/mpeg",
            durationMs = totalDurationMs,
            lrcText = lrcText
        )
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = withContext(Dispatchers.IO) {
        val preset = EdgeVoiceCatalog.findByPresetOrVoiceId(settings.edgePresetId, settings.edgeVoiceId)
        val result = synthesizeChunkWithRetry(previewText, settings, preset)
        outputDir.mkdirs()
        val previewFile = File(outputDir, "preview_edge.mp3")
        previewFile.writeBytes(result.mp3Bytes)
        previewFile
    }

    private fun alignChunkLines(
        lines: List<String>,
        chunkStartMs: Long,
        chunkDurationMs: Long,
        boundaries: List<EdgeBoundaryMark>
    ): List<TimedTextLine> {
        val sentenceMarks = boundaries.filter { it.type == "SentenceBoundary" }
        val marks = if (sentenceMarks.size >= lines.size) sentenceMarks else emptyList()
        if (marks.isEmpty()) {
            return LrcTimelineBuilder.distributeChunkTimeline(lines, chunkStartMs, chunkDurationMs)
        }
        return lines.mapIndexed { idx, line ->
            val offset = marks.getOrNull(idx)?.offsetMs ?: ((chunkDurationMs * idx) / lines.size.coerceAtLeast(1))
            TimedTextLine(startTimeMs = chunkStartMs + offset, text = line)
        }
    }

    private suspend fun synthesizeChunkWithRetry(
        text: String,
        settings: AudiobookTtsSettings,
        preset: EdgeVoicePreset
    ): EdgeChunkAudio {
        var lastError: Throwable? = null
        repeat(3) { attemptIndex ->
            val attempt = runCatching {
                withTimeout(35_000L) {
                    synthesizeChunkOnce(text, settings, preset)
                }
            }
            attempt.onSuccess { return it }
            lastError = attempt.exceptionOrNull()
            if (attemptIndex < 2) delay(350L * (attemptIndex + 1))
        }
        throw TtsSynthesisException(
            lastError?.message ?: "Edge 语音合成连接失败",
            lastError
        )
    }

    private suspend fun synthesizeChunkOnce(
        text: String,
        settings: AudiobookTtsSettings,
        preset: EdgeVoicePreset
    ): EdgeChunkAudio {
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val url = EdgeTtsProtocol.buildWebSocketUrl(connectionId)
        val reqBuilder = Request.Builder().url(url)
        EdgeTtsProtocol.buildWebSocketHeaders().forEach { (name, value) ->
            reqBuilder.header(name, value)
        }
        val request = reqBuilder.build()

        val deferred = CompletableDeferred<EdgeChunkAudio>()
        val audioOut = ByteArrayOutputStream()
        val boundaries = mutableListOf<EdgeBoundaryMark>()

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(EdgeTtsProtocol.buildSpeechConfigMessage())
                webSocket.send(
                    EdgeTtsProtocol.buildSsmlMessage(
                        requestId = requestId,
                        voiceId = preset.id,
                        rate = settings.speechRate,
                        pitch = settings.pitch,
                        text = text,
                        pitchOffsetHz = preset.pitchOffsetHz,
                        rateOffsetPercent = preset.rateOffsetPercent,
                        localeHint = preset.locale
                    )
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                boundaries += EdgeTtsProtocol.parseBoundaryMetadata(text)
                if (EdgeTtsProtocol.isTurnEndMessage(text)) {
                    val bytes = audioOut.toByteArray()
                    if (bytes.isEmpty()) {
                        deferred.completeExceptionally(TtsSynthesisException("Edge TTS 未返回音频数据"))
                    } else {
                        deferred.complete(EdgeChunkAudio(bytes, boundaries.toList(), 0L))
                    }
                    webSocket.close(1000, "done")
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                EdgeTtsProtocol.extractAudioPayloadFromBinaryFrame(bytes.toByteArray())?.let { payload ->
                    audioOut.write(payload)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (response?.code == 403) {
                    EdgeTtsSecMsGecV2.adjustClockSkewFromHttpDate(response.header("Date"))
                }
                if (!deferred.isCompleted) {
                    val code = response?.code?.let { " (HTTP $it)" }.orEmpty()
                    deferred.completeExceptionally(TtsSynthesisException("Edge WebSocket 异常$code: ${t.message}", t))
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!deferred.isCompleted) {
                    val bytes = audioOut.toByteArray()
                    if (bytes.isNotEmpty()) {
                        deferred.complete(EdgeChunkAudio(bytes, boundaries.toList(), 0L))
                    } else {
                        deferred.completeExceptionally(TtsSynthesisException("Edge 连接提前关闭: $code $reason"))
                    }
                }
            }
        })

        return try {
            deferred.await()
        } catch (t: Throwable) {
            ws.cancel()
            throw t
        }
    }
}
