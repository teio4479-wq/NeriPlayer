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
import android.media.AudioAttributes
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

data class SystemTtsEngineInfo(
    val packageName: String,
    val label: String
)

internal class SystemAndroidTtsSynthesizer(
    private val context: Context
) : TtsSynthesizer {
    private val ttsMutex = Mutex()
    private val callbacks = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    @Volatile
    private var cachedTts: TextToSpeech? = null

    @Volatile
    private var cachedEnginePackage: String = ""

    override suspend fun synthesizeChapter(
        chapterTitle: String,
        paragraphs: List<String>,
        settings: AudiobookTtsSettings,
        outputDir: File,
        fileBaseName: String,
        onProgress: (Float) -> Unit
    ): SynthesizedAudioChapter = ttsMutex.withLock {
        val lines = buildList {
            if (chapterTitle.isNotBlank()) add(chapterTitle)
            addAll(paragraphs.map { it.trim() }.filter { it.isNotEmpty() })
        }
        if (lines.isEmpty()) throw TtsSynthesisException("章节正文为空")

        val chunks = LrcTimelineBuilder.splitIntoSynthesisChunks(lines, maxCharsPerChunk = 300)
        val tempDir = File(outputDir, "tmp_$fileBaseName")
        withContext(Dispatchers.IO) { tempDir.mkdirs() }
        val tempFiles = mutableListOf<File>()
        val timedLines = mutableListOf<TimedTextLine>()
        var elapsedMs = 0L

        val tts = ensureInitializedMain(settings)
        try {
            chunks.forEachIndexed { idx, chunk ->
                val wavFile = File(tempDir, "part_$idx.wav")
                synthesizeToFileAwait(tts, chunk.combinedText, wavFile, settings)
                val durMs = withContext(Dispatchers.IO) {
                    AudioSegmentMerger.readWavDurationMs(wavFile).coerceAtLeast(250L)
                }
                tempFiles += wavFile
                timedLines += LrcTimelineBuilder.distributeChunkTimeline(chunk.lines, elapsedMs, durMs)
                elapsedMs += durMs
                onProgress((idx + 1).toFloat() / chunks.size.toFloat())
            }
            val finalFile = File(outputDir, "$fileBaseName.wav")
            val totalDurationMs = withContext(Dispatchers.IO) {
                AudioSegmentMerger.mergeWavSegments(tempFiles, finalFile).coerceAtLeast(elapsedMs)
            }
            SynthesizedAudioChapter(
                audioFile = finalFile,
                mimeType = "audio/wav",
                durationMs = totalDurationMs,
                lrcText = LrcTimelineBuilder.buildFromTimedLines(timedLines)
            )
        } finally {
            withContext(Dispatchers.IO) { tempDir.deleteRecursively() }
        }
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = ttsMutex.withLock {
        withContext(Dispatchers.IO) { outputDir.mkdirs() }
        val outFile = File(outputDir, "preview_system_${System.currentTimeMillis()}.wav")
        val tts = ensureInitializedMain(settings)
        synthesizeToFileAwait(tts, previewText, outFile, settings)
        outFile
    }

    suspend fun speakDirectPreview(
        previewText: String,
        settings: AudiobookTtsSettings
    ) = ttsMutex.withLock {
        var tts = ensureInitializedMain(settings)
        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        callbacks[utteranceId] = deferred
        var enqueueResult = withContext(Dispatchers.Main) {
            runCatching {
                tts.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts.speak(previewText, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
        }
        if (enqueueResult != TextToSpeech.SUCCESS) {
            invalidateCachedTtsMain()
            tts = ensureInitializedMain(settings)
            enqueueResult = withContext(Dispatchers.Main) {
                tts.speak(previewText, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId)
            }
        }
        if (enqueueResult != TextToSpeech.SUCCESS) {
            callbacks.remove(utteranceId)
            throw TtsSynthesisException("系统 TTS 直接播报失败 (code=$enqueueResult)")
        }
        try {
            withTimeout(20_000L) { deferred.await() }
        } finally {
            callbacks.remove(utteranceId)
        }
    }

    fun stopSpeaking() {
        cachedTts?.let { tts ->
            runCatching { tts.stop() }
        }
    }

    suspend fun queryInstalledEngines(): List<SystemTtsEngineInfo> = ttsMutex.withLock {
        runCatching {
            val tts = cachedTts ?: ensureInitializedMain(
                AudiobookTtsSettings(systemEnginePackage = cachedEnginePackage)
            )
            withContext(Dispatchers.Main) {
                tts.engines.orEmpty()
                    .map { info ->
                        SystemTtsEngineInfo(
                            packageName = info.name.orEmpty(),
                            label = info.label?.takeIf { it.isNotBlank() } ?: info.name.orEmpty()
                        )
                    }
                    .filter { it.packageName.isNotBlank() }
                    .distinctBy { it.packageName }
                    .sortedBy { it.label }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun queryInstalledChineseVoices(enginePackage: String = ""): List<SystemTtsVoiceInfo> = ttsMutex.withLock {
        runCatching {
            val tts = ensureInitializedMain(AudiobookTtsSettings(systemEnginePackage = enginePackage))
            withContext(Dispatchers.Main) {
                tts.voices.orEmpty()
                    .filter { voice ->
                        val lang = voice.locale?.language.orEmpty().lowercase(Locale.ROOT)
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

    private suspend fun invalidateCachedTtsMain() {
        val prev = cachedTts
        cachedTts = null
        cachedEnginePackage = ""
        if (prev != null) {
            withContext(Dispatchers.Main) { runCatching { prev.shutdown() } }
        }
    }

    private suspend fun ensureInitializedMain(settings: AudiobookTtsSettings): TextToSpeech {
        val targetPackage = settings.systemEnginePackage.trim()
        val existing = cachedTts
        if (existing != null && cachedEnginePackage == targetPackage) {
            val alive = withContext(Dispatchers.Main) {
                runCatching {
                    configureTtsVoice(existing, settings)
                    true
                }.getOrDefault(false)
            }
            if (alive) return existing
            invalidateCachedTtsMain()
        } else if (existing != null) {
            invalidateCachedTtsMain()
        }

        val initDeferred = CompletableDeferred<Int>()
        val created = withContext(Dispatchers.Main) {
            lateinit var holder: TextToSpeech
            val listener = TextToSpeech.OnInitListener { status ->
                initDeferred.complete(status)
            }
            holder = if (targetPackage.isNotBlank()) {
                TextToSpeech(context.applicationContext, listener, targetPackage)
            } else {
                TextToSpeech(context.applicationContext, listener)
            }
            holder
        }

        val status = try {
            withTimeout(12_000L) { initDeferred.await() }
        } catch (t: Throwable) {
            withContext(Dispatchers.Main) { runCatching { created.shutdown() } }
            throw TtsSynthesisException("系统 TTS 服务响应超时，请确认已安装并启用所选语音引擎", t)
        }

        if (status != TextToSpeech.SUCCESS) {
            withContext(Dispatchers.Main) { runCatching { created.shutdown() } }
            throw TtsSynthesisException("系统 TTS 初始化失败 (status=$status)，请在系统设置中检查语音引擎")
        }

        withContext(Dispatchers.Main) {
            attachProgressListener(created)
            configureTtsVoice(created, settings)
        }
        cachedTts = created
        cachedEnginePackage = targetPackage
        return created
    }

    private fun attachProgressListener(tts: TextToSpeech) {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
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
    }

    private fun configureTtsVoice(tts: TextToSpeech, settings: AudiobookTtsSettings) {
        val voices = runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
        val selectedVoice = settings.systemVoiceName
            .takeIf { it.isNotBlank() }
            ?.let { target -> voices.firstOrNull { it.name == target } }
        if (selectedVoice != null) {
            tts.voice = selectedVoice
        } else {
            val locales = listOf(Locale.SIMPLIFIED_CHINESE, Locale.CHINA, Locale.CHINESE, Locale.getDefault())
            val supported = locales.firstOrNull { locale ->
                val res = runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (supported == null) {
                voices.firstOrNull { voice ->
                    val lang = voice.locale?.language.orEmpty().lowercase(Locale.ROOT)
                    lang == "zh" || lang == "cmn"
                }?.let { tts.voice = it }
            }
        }
        tts.setSpeechRate(settings.speechRate.coerceIn(0.5f, 2.0f))
        tts.setPitch(settings.pitch.coerceIn(0.5f, 1.5f))
    }

    private suspend fun synthesizeToFileAwait(
        tts: TextToSpeech,
        text: String,
        targetFile: File,
        settings: AudiobookTtsSettings
    ) {
        withContext(Dispatchers.IO) {
            targetFile.parentFile?.mkdirs()
            if (targetFile.exists()) targetFile.delete()
        }
        val utteranceId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        callbacks[utteranceId] = deferred
        var activeTts = tts
        var code = withContext(Dispatchers.Main) {
            runCatching { activeTts.synthesizeToFile(text, Bundle(), targetFile, utteranceId) }
                .getOrDefault(TextToSpeech.ERROR)
        }
        if (code != TextToSpeech.SUCCESS) {
            invalidateCachedTtsMain()
            activeTts = ensureInitializedMain(settings)
            code = withContext(Dispatchers.Main) {
                activeTts.synthesizeToFile(text, Bundle(), targetFile, utteranceId)
            }
        }
        if (code != TextToSpeech.SUCCESS) {
            callbacks.remove(utteranceId)
            throw TtsSynthesisException("系统 TTS 合成入队失败 (code=$code)")
        }
        try {
            withTimeout(30_000L) { deferred.await() }
        } finally {
            callbacks.remove(utteranceId)
        }
        val validDurationMs = withContext(Dispatchers.IO) {
            if (!targetFile.exists() || targetFile.length() <= 44L) 0L
            else AudioSegmentMerger.readWavDurationMs(targetFile)
        }
        if (validDurationMs <= 0L) {
            throw TtsSynthesisException("系统 TTS 未生成有效音频内容，请检查系统语音数据包")
        }
    }
}
