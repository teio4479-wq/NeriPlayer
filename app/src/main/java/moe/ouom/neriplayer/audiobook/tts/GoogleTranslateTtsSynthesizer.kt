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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.audiobook.audio.AudioSegmentMerger
import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

internal class GoogleTranslateTtsSynthesizer(
    private val httpClient: OkHttpClient
) : TtsSynthesizer {

    private data class ChunkResult(
        val bytes: ByteArray,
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
        val allParagraphs = buildList {
            if (chapterTitle.isNotBlank()) add(chapterTitle)
            addAll(paragraphs)
        }
        val chunks = LrcTimelineBuilder.splitIntoSynthesisChunks(allParagraphs, maxCharsPerChunk = 140)
        if (chunks.isEmpty()) throw TtsSynthesisException("章节正文为空")

        outputDir.mkdirs()
        val semaphore = Semaphore(2)
        val completed = AtomicInteger(0)
        val results = coroutineScope {
            chunks.mapIndexed { index, chunk ->
                async {
                    semaphore.withPermit {
                        val mp3 = fetchAudioChunk(chunk.combinedText, settings)
                        val tmpFile = File(outputDir, "${fileBaseName}_gseg_$index.mp3")
                        tmpFile.writeBytes(mp3)
                        val durMs = AudioSegmentMerger.probeDurationMs(tmpFile, fallbackBitrateKbps = 32)
                            .coerceAtLeast(300L)
                        tmpFile.delete()
                        onProgress(completed.incrementAndGet().toFloat() / chunks.size.toFloat())
                        ChunkResult(mp3, durMs)
                    }
                }
            }.awaitAll()
        }

        val mp3Segments = mutableListOf<ByteArray>()
        val timedLines = mutableListOf<TimedTextLine>()
        var elapsedMs = 0L
        chunks.forEachIndexed { idx, chunk ->
            val item = results[idx]
            mp3Segments += item.bytes
            timedLines += LrcTimelineBuilder.distributeChunkTimeline(chunk.lines, elapsedMs, item.durationMs)
            elapsedMs += item.durationMs
        }

        val finalFile = File(outputDir, "$fileBaseName.mp3")
        AudioSegmentMerger.mergeMp3Segments(mp3Segments, finalFile)
        val totalDurationMs = AudioSegmentMerger.probeDurationMs(finalFile, fallbackBitrateKbps = 32)
            .coerceAtLeast(elapsedMs)
        SynthesizedAudioChapter(
            audioFile = finalFile,
            mimeType = "audio/mpeg",
            durationMs = totalDurationMs,
            lrcText = LrcTimelineBuilder.buildFromTimedLines(timedLines)
        )
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = withContext(Dispatchers.IO) {
        val mp3 = fetchAudioChunk(previewText.take(140), settings)
        outputDir.mkdirs()
        val outFile = File(outputDir, "preview_google.mp3")
        outFile.writeBytes(mp3)
        outFile
    }

    private fun fetchAudioChunk(text: String, settings: AudiobookTtsSettings): ByteArray {
        val cleanText = EdgeTtsProtocol.sanitizeSsmlText(text).trim()
        if (cleanText.isEmpty()) throw TtsSynthesisException("文本内容为空")
        val lang = resolveTargetLanguage(settings.edgeVoiceId)
        val encoded = URLEncoder.encode(cleanText, StandardCharsets.UTF_8.name())
        val speed = String.format(Locale.US, "%.2f", settings.speechRate.coerceIn(0.5f, 2.0f))
        val endpoints = listOf(
            "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=gtx&tl=$lang&ttsspeed=$speed&q=$encoded",
            "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$lang&ttsspeed=$speed&q=$encoded"
        )
        var lastError: Throwable? = null
        for (url in endpoints) {
            val attempt = runCatching { requestMp3(url) }
            attempt.onSuccess { return it }
            lastError = attempt.exceptionOrNull()
        }
        throw TtsSynthesisException(lastError?.message ?: "Google 在线 TTS 请求失败", lastError)
    }

    private fun requestMp3(url: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", EdgeTtsProtocol.USER_AGENT)
            .header("Referer", "https://translate.google.com/")
            .build()
        httpClient.newCall(request).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                throw TtsSynthesisException("Google TTS HTTP ${response.code}")
            }
            if (!isValidAudioPayload(response.header("Content-Type"), bytes)) {
                throw TtsSynthesisException("Google TTS 返回了非音频响应")
            }
            return bytes
        }
    }

    private fun resolveTargetLanguage(edgeVoiceId: String): String = when {
        edgeVoiceId.startsWith("zh-HK", ignoreCase = true) -> "yue"
        edgeVoiceId.startsWith("zh-TW", ignoreCase = true) -> "zh-TW"
        else -> "zh-CN"
    }

    internal companion object {
        fun isValidAudioPayload(contentType: String?, bytes: ByteArray): Boolean {
            if (bytes.size <= 128) return false
            val ct = contentType.orEmpty().lowercase(Locale.ROOT)
            if (ct.contains("text/html") || ct.contains("application/json") || ct.contains("text/plain")) {
                return false
            }
            val firstChar = bytes.firstOrNull { !it.toInt().toChar().isWhitespace() }?.toInt()?.toChar()
            if (firstChar == '<' || firstChar == '{') return false
            return true
        }
    }
}
