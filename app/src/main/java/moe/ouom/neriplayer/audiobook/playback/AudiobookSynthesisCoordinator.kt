package moe.ouom.neriplayer.audiobook.playback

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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.audiobook.schema.AudiobookSynthesisStatus
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import moe.ouom.neriplayer.audiobook.schema.cacheSignature
import moe.ouom.neriplayer.audiobook.storage.AudiobookRepository
import moe.ouom.neriplayer.audiobook.storage.AudiobookTtsPreferences
import moe.ouom.neriplayer.audiobook.tts.CompositeTtsSynthesizer
import moe.ouom.neriplayer.common.logging.NPLogger
import java.util.concurrent.ConcurrentHashMap

internal class AudiobookSynthesisCoordinator(
    private val repository: AudiobookRepository,
    private val ttsPrefs: AudiobookTtsPreferences,
    private val synthesizer: CompositeTtsSynthesizer
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        NPLogger.e("NERI-AudiobookTTS", "Uncaught coroutine error in synthesis coordinator", throwable)
    }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob() + exceptionHandler)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<SynthesizedAudioChapter>>()

    private val _synthesisStatusFlow = MutableStateFlow<AudiobookSynthesisStatus?>(null)
    val synthesisStatusFlow: StateFlow<AudiobookSynthesisStatus?> = _synthesisStatusFlow.asStateFlow()

    suspend fun ensureChapterSynthesized(
        bookId: String,
        chapterIndex: Int,
        settings: AudiobookTtsSettings = ttsPrefs.current(),
        reportUiProgress: Boolean = true
    ): SynthesizedAudioChapter {
        val sig = settings.cacheSignature()
        repository.findCachedChapter(bookId, chapterIndex, sig)?.let { cached ->
            return cached
        }
        val key = "$bookId:$chapterIndex:$sig"
        val existing = inFlight[key]
        if (existing != null) {
            return existing.await()
        }
        val created = CompletableDeferred<SynthesizedAudioChapter>()
        val winner = inFlight.putIfAbsent(key, created)
        if (winner != null) {
            return winner.await()
        }
        return runSynthesisTask(key, created, bookId, chapterIndex, settings, sig, reportUiProgress)
    }

    fun scheduleNextChapterPreSynthesis(bookId: String, currentChapterIndex: Int) {
        val settings = ttsPrefs.current()
        if (!settings.preSynthesizeNextChapter) return
        val book = repository.getBook(bookId) ?: return
        val nextIndex = currentChapterIndex + 1
        if (nextIndex !in book.chapters.indices) return
        val sig = settings.cacheSignature()
        if (repository.isChapterCached(bookId, nextIndex, sig)) return
        scope.launch {
            runCatching {
                ensureChapterSynthesized(bookId, nextIndex, settings, reportUiProgress = false)
            }.onFailure {
                NPLogger.w("NERI-AudiobookTTS", "Pre-synthesis failed for $bookId#$nextIndex: ${it.message}")
            }
        }
    }

    private suspend fun runSynthesisTask(
        key: String,
        deferred: CompletableDeferred<SynthesizedAudioChapter>,
        bookId: String,
        chapterIndex: Int,
        settings: AudiobookTtsSettings,
        signature: String,
        reportUiProgress: Boolean
    ): SynthesizedAudioChapter {
        try {
            val book = repository.getBook(bookId)
                ?: throw IllegalStateException("未找到有声书记录: $bookId")
            val chapterMeta = book.chapters.getOrNull(chapterIndex)
                ?: throw IllegalArgumentException("章节索引无效: $chapterIndex")
            val paragraphs = repository.readChapterParagraphs(bookId, chapterIndex)
            if (reportUiProgress) {
                _synthesisStatusFlow.value = AudiobookSynthesisStatus(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    stageText = "0%",
                    progress = 0f,
                    isSynthesizing = true
                )
            }
            val result = synthesizer.synthesizeChapter(
                chapterTitle = chapterMeta.title,
                paragraphs = paragraphs,
                settings = settings,
                outputDir = repository.chapterCacheDir(bookId),
                fileBaseName = repository.chapterCacheBaseName(chapterIndex, signature),
                onProgress = { progress ->
                    if (reportUiProgress) {
                        val pct = (progress * 100f).toInt().coerceIn(0, 100)
                        _synthesisStatusFlow.value = AudiobookSynthesisStatus(
                            bookId = bookId,
                            chapterIndex = chapterIndex,
                            stageText = "$pct%",
                            progress = progress,
                            isSynthesizing = true
                        )
                    }
                }
            )
            repository.saveChapterLrc(bookId, chapterIndex, signature, result.lrcText)
            if (reportUiProgress) _synthesisStatusFlow.value = null
            deferred.complete(result)
            return result
        } catch (t: Throwable) {
            if (reportUiProgress) {
                _synthesisStatusFlow.value = AudiobookSynthesisStatus(
                    bookId = bookId,
                    chapterIndex = chapterIndex,
                    stageText = "",
                    progress = 0f,
                    isSynthesizing = false,
                    errorMessage = t.message
                )
            }
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(key, deferred)
        }
    }

    fun clearStatus() {
        _synthesisStatusFlow.value = null
    }
}
