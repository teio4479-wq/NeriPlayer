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

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.audiobook.audio.AudioSegmentMerger
import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SystemTtsVoiceInfo(
    val name: String,
    val localeLabel: String
)

internal class SystemAndroidTtsSynthesizer(
    private val context: Context
) : TtsSynthesizer {
    private val ttsMutex = Mutex()

    override suspend fun synthesizeChapter(
        chapterTitle: String,
        paragraphs: List<String>,
        settings: AudiobookTtsSettings,
        outputDir: File,
        fileBaseName: String,
        onProgress: (Float) -> Unit
    ): SynthesizedAudioChapter = ttsMutex.withLock {
        withContext(Dispatchers.IO) {
            val lines = buildList {
                if (chapterTitle.isNotBlank()) add(chapterTitle)
                addAll(paragraphs.map { it.trim() }.filter { it.isNotEmpty() })
            }
            if (lines.isEmpty()) throw TtsSynthesisException("章节正文为空")

            val chunks = LrcTimelineBuilder.splitIntoSynthesisChunks(lines, maxCharsPerChunk = 300)
            val tempDir = File(outputDir, "tmp_$fileBaseName").apply { mkdirs() }
            val tempFiles = mutableListOf<File>()
            val timedLines = mutableListOf<TimedTextLine>()
            var elapsedMs = 0L

            withInitializedTts(settings) { tts, callbacks ->
                try {
                    chunks.forEachIndexed { idx, chunk ->
                        val wavFile = File(tempDir, "part_$idx.wav")
                        synthesizeToFileAwait(tts, callbacks, chunk.combinedText, wavFile)
                        val durMs = AudioSegmentMerger.readWavDurationMs(wavFile).coerceAtLeast(250L)
                        tempFiles += wavFile
                        timedLines += LrcTimelineBuilder.distributeChunkTimeline(chunk.lines, elapsedMs, durMs)
                        elapsedMs += durMs
                        onProgress((idx + 1).toFloat() / chunks.size.toFloat())
                    }
                    val finalFile = File(outputDir, "$fileBaseName.wav")
                    val totalDurationMs = AudioSegmentMerger.mergeWavSegments(tempFiles, finalFile)
                        .coerceAtLeast(elapsedMs)
                    SynthesizedAudioChapter(
                        audioFile = finalFile,
                        mimeType = "audio/wav",
                        durationMs = totalDurationMs,
                        lrcText = LrcTimelineBuilder.buildFromTimedLines(timedLines)
                    )
                } finally {
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = ttsMutex.withLock {
        withContext(Dispatchers.IO) {
            outputDir.mkdirs()
            val outFile = File(outputDir, "preview_system.wav")
            withInitializedTts(settings) { tts, callbacks ->
                synthesizeToFileAwait(tts, callbacks, previewText, outFile)
            }
            outFile
        }
    }

    suspend fun queryInstalledChineseVoices(): List<SystemTtsVoiceInfo> = ttsMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                withInitializedTts(AudiobookTtsSettings()) { tts, _ ->
                    tts.voices.orEmpty()
                        .filter { voice ->
                            val lang = voice.locale?.language.orEmpty().lowercase()
                            lang == "zh" || lang == "cmn" || lang == "yue"
                        }
                        .sortedBy { it.name }
                        .map { voice ->
                            SystemTtsVoiceInfo(
                                name = voice.name,
                                localeLabel = voice.locale?.displayName ?: "中文"
                            )
                        }
                }
            }.getOrDefault(emptyList())
        }
    }

    private suspend fun <T> withInitializedTts(
        settings: AudiobookTtsSettings,
        block: suspend (TextToSpeech, ConcurrentHashMap<String, CompletableDeferred<Unit>>) -> T
    ): T {
        val initDeferred = CompletableDeferred<Int>()
        val callbacks = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        var ttsInstance: TextToSpeech? = null
        ttsInstance = TextToSpeech(context.applicationContext) { status ->
            initDeferred.complete(status)
        }
        return try {
            val status = withTimeout(10_000L) { initDeferred.await() }
            if (status != TextToSpeech.SUCCESS) {
                throw TtsSynthesisException("系统 TTS 初始化失败 (status=$status)")
            }
            ttsInstance.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { callbacks.remove(it)?.complete(Unit) }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let {
                        callbacks.remove(it)?.completeExceptionally(TtsSynthesisException("系统 TTS 合成失败"))
                    }
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    utteranceId?.let {
                        callbacks.remove(it)?.completeExceptionally(
                            TtsSynthesisException("系统 TTS 合成失败 (code=$errorCode)")
                        )
                    }
                }
            })
            configureTtsVoice(ttsInstance, settings)
            block(ttsInstance, callbacks)
        } finally {
            runCatching { ttsInstance.stop() }
            runCatching { ttsInstance.shutdown() }
        }
    }

    private fun configureTtsVoice(tts: TextToSpeech, settings: AudiobookTtsSettings) {
        val selectedVoice = settings.systemVoiceName
            .takeIf { it.isNotBlank() }
            ?.let { target -> tts.voices?.firstOrNull { it.name == target } }
        if (selectedVoice != null) {
            tts.voice = selectedVoice
        } else {
            val result = tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.language = Locale.CHINESE
            }
        }
        tts.setSpeechRate(settings.speechRate.coerceIn(0.5f, 2.0f))
        tts.setPitch(settings.pitch.coerceIn(0.5f, 1.5f))
    }

    private suspend fun synthesizeToFileAwait(
        tts: TextToSpeech,
        callbacks: ConcurrentHashMap<String, CompletableDeferred<Unit>>,
        text: String,
        targetFile: File
    ) {
        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        callbacks[utteranceId] = deferred
        val code = tts.synthesizeToFile(text, Bundle(), targetFile, utteranceId)
        if (code != TextToSpeech.SUCCESS) {
            callbacks.remove(utteranceId)
            throw TtsSynthesisException("系统 TTS 请求入队失败 (code=$code)")
        }
        withTimeout(30_000L) { deferred.await() }
        if (!targetFile.exists() || targetFile.length() == 0L) {
            throw TtsSynthesisException("系统 TTS 未生成有效音频文件")
        }
    }
}
