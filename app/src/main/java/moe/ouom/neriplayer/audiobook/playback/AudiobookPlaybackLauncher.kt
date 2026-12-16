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

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.schema.AudiobookRecord
import moe.ouom.neriplayer.audiobook.schema.AudiobookSynthesisStatus
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.audiobook.schema.cacheSignature
import moe.ouom.neriplayer.audiobook.storage.AudiobookFolderScanSummary
import moe.ouom.neriplayer.audiobook.storage.AudiobookFolderScanner
import moe.ouom.neriplayer.audiobook.storage.AudiobookRepository
import moe.ouom.neriplayer.audiobook.storage.AudiobookTtsPreferences
import moe.ouom.neriplayer.audiobook.tts.CompositeTtsSynthesizer
import moe.ouom.neriplayer.audiobook.tts.PreviewSynthesisResult
import moe.ouom.neriplayer.audiobook.tts.SystemTtsVoiceInfo
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherChannels
import moe.ouom.neriplayer.network.proxy.DynamicProxySelector
import moe.ouom.neriplayer.network.proxy.NetworkDns
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit
import kotlin.math.absoluteValue

class AudiobookPlaybackLauncher private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    val repository = AudiobookRepository(appContext)
    val ttsPrefs = AudiobookTtsPreferences(appContext)
    private val folderScanner = AudiobookFolderScanner(appContext, repository)

    // 专用 TTS 网络客户端：不挂载 B 站/YouTube/Subsonic 业务拦截器，保留代理与长 WebSocket 心跳
    private val ttsOkHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(NetworkDns)
        .proxySelector(DynamicProxySelector)
        .connectTimeout(12L, TimeUnit.SECONDS)
        .readTimeout(45L, TimeUnit.SECONDS)
        .writeTimeout(15L, TimeUnit.SECONDS)
        .pingInterval(15L, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val synthesizer = CompositeTtsSynthesizer(appContext, ttsOkHttpClient)
    private val coordinator = AudiobookSynthesisCoordinator(repository, ttsPrefs, synthesizer)
    private val localServer = AudiobookLocalHttpServer { bookId, chapterIndex, sig ->
        val settings = ttsPrefs.current()
        val result = if (sig == settings.cacheSignature()) {
            coordinator.ensureChapterSynthesized(bookId, chapterIndex, settings, reportUiProgress = true)
        } else {
            repository.findCachedChapter(bookId, chapterIndex, sig)
                ?: coordinator.ensureChapterSynthesized(bookId, chapterIndex, settings, reportUiProgress = true)
        }
        hydrateChapterMetadataIfPlaying(bookId, chapterIndex, result)
        result
    }

    @Volatile
    private var observerStarted = false

    @Volatile
    private var previewPlayer: MediaPlayer? = null

    private val _isPreviewPlayingFlow = MutableStateFlow(false)
    val isPreviewPlayingFlow: StateFlow<Boolean> = _isPreviewPlayingFlow.asStateFlow()

    val synthesisStatusFlow: StateFlow<AudiobookSynthesisStatus?> = coordinator.synthesisStatusFlow

    suspend fun playChapter(bookId: String, chapterIndex: Int, resumePositionMs: Long = 0L) {
        stopPreview()
        ensurePlayerObserverStarted()
        localServer.ensureStarted()
        val book = repository.getBook(bookId) ?: return
        val targetIndex = chapterIndex.coerceIn(0, (book.chapters.size - 1).coerceAtLeast(0))
        val settings = ttsPrefs.current()
        val signature = settings.cacheSignature()
        val synthesized = coordinator.ensureChapterSynthesized(bookId, targetIndex, settings, reportUiProgress = true)
        val queue = buildBookSongQueue(book, targetIndex, signature, synthesized)

        PlayerManager.playPlaylist(queue, targetIndex)
        if (resumePositionMs > 0L) {
            PlayerManager.seekTo(resumePositionMs)
        }
        repository.updateReadingProgress(bookId, targetIndex, resumePositionMs)
        coordinator.scheduleNextChapterPreSynthesis(bookId, targetIndex)
    }

    suspend fun scanFolderAndImport(
        treeUri: android.net.Uri,
        onProgress: (processed: Int, total: Int, currentName: String) -> Unit
    ): AudiobookFolderScanSummary = folderScanner.scanFolderAndImport(treeUri, onProgress)

    suspend fun previewVoice(settings: AudiobookTtsSettings): PreviewSynthesisResult {
        stopPreview()
        if (PlayerManager.isPlayingFlow.value) {
            PlayerManager.pause()
        }
        val sampleText = "欢迎使用音理播放器有声小说功能，祝您听书愉快。"
        val previewDir = File(appContext.cacheDir, "audiobook_preview")
        val synthResult = synthesizer.synthesizePreviewWithFallback(sampleText, settings, previewDir)
        if (synthResult.spokeDirectly) {
            return synthResult
        }
        val file = synthResult.audioFile ?: return synthResult
        return try {
            playPreviewFile(file)
            synthResult
        } catch (playErr: Throwable) {
            NPLogger.w("NERI-AudiobookTTS", "MediaPlayer preview failed, fallback to direct speak: ${playErr.message}")
            synthesizer.speakDirectSystemPreview(sampleText, settings)
            PreviewSynthesisResult(
                audioFile = null,
                usedEngine = TtsEngineKind.SYSTEM_ANDROID,
                notice = synthResult.notice ?: "试听播放器异常，已切换系统 TTS 直接朗读",
                spokeDirectly = true
            )
        }
    }

    fun stopPreview() {
        previewPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        previewPlayer = null
        _isPreviewPlayingFlow.value = false
        synthesizer.stopDirectSystemPreview()
    }

    suspend fun querySystemVoices(): List<SystemTtsVoiceInfo> = synthesizer.querySystemVoices()

    fun clearSynthesisStatus() = coordinator.clearStatus()

    private fun hydrateChapterMetadataIfPlaying(
        bookId: String,
        chapterIndex: Int,
        synthesized: SynthesizedAudioChapter
    ) {
        scope.launch {
            val current = PlayerManager.currentSongFlow.value ?: return@launch
            if (current.audioId != bookId || current.subAudioId?.toIntOrNull() != chapterIndex) return@launch
            val updated = current.copy(
                matchedLyric = synthesized.lrcText.ifBlank { current.matchedLyric },
                lyricSyncEdited = true,
                durationMs = synthesized.durationMs.takeIf { it > 0L } ?: current.durationMs
            )
            if (updated != current) {
                PlayerManager.hydrateSongMetadata(current, updated)
            }
        }
    }

    private fun buildBookSongQueue(
        book: AudiobookRecord,
        activeIndex: Int,
        signature: String,
        activeSynthesized: SynthesizedAudioChapter
    ): List<SongItem> {
        val coverUrl = book.coverFilePath?.let { File(it).toURI().toString() }
        return book.chapters.map { chapter ->
            val cached = if (chapter.index == activeIndex) {
                activeSynthesized
            } else {
                repository.findCachedChapter(book.id, chapter.index, signature)
            }
            val lyric = cached?.lrcText?.takeIf { it.isNotBlank() }
                ?: LrcTimelineBuilder.buildFallbackPlainLrc(
                    repository.readChapterParagraphs(book.id, chapter.index)
                )
            val streamUrl = localServer.buildChapterUrl(book.id, chapter.index, signature)
            val stableNumericId = ("ab:${book.id}:${chapter.index}:$signature".hashCode().toLong().absoluteValue) + 9_000_000_000L
            SongItem(
                id = stableNumericId,
                name = chapter.title,
                artist = "${book.title} · ${book.author}",
                album = book.title,
                albumId = book.id.hashCode().toLong().absoluteValue,
                durationMs = cached?.durationMs ?: 0L,
                coverUrl = coverUrl,
                matchedLyric = lyric,
                lyricSyncEdited = true,
                channelId = ListenTogetherChannels.LOCAL,
                audioId = book.id,
                subAudioId = chapter.index.toString(),
                playlistContextId = "$AUDIOBOOK_CONTEXT_PREFIX${book.id}",
                streamUrl = streamUrl
            )
        }
    }

    private fun ensurePlayerObserverStarted() {
        if (observerStarted) return
        observerStarted = true
        scope.launch {
            PlayerManager.currentSongFlow.collect { song ->
                val bookId = song?.playlistContextId
                    ?.takeIf { it.startsWith(AUDIOBOOK_CONTEXT_PREFIX) }
                    ?.removePrefix(AUDIOBOOK_CONTEXT_PREFIX)
                    ?: return@collect
                val chapterIndex = song.subAudioId?.toIntOrNull() ?: return@collect
                repository.updateReadingProgress(bookId, chapterIndex, PlayerManager.playbackPositionFlow.value)
                coordinator.scheduleNextChapterPreSynthesis(bookId, chapterIndex)
            }
        }
        scope.launch {
            var lastSavedPos = -1L
            PlayerManager.playbackPositionFlow.collect { pos ->
                val song = PlayerManager.currentSongFlow.value ?: return@collect
                val bookId = song.playlistContextId
                    ?.takeIf { it.startsWith(AUDIOBOOK_CONTEXT_PREFIX) }
                    ?.removePrefix(AUDIOBOOK_CONTEXT_PREFIX)
                    ?: return@collect
                val chapterIndex = song.subAudioId?.toIntOrNull() ?: return@collect
                if ((pos - lastSavedPos).absoluteValue >= 5_000L) {
                    lastSavedPos = pos
                    repository.updateReadingProgress(bookId, chapterIndex, pos)
                }
            }
        }
    }

    private suspend fun playPreviewFile(file: File) {
        if (!file.exists() || file.length() <= 0L) {
            throw IllegalStateException("试听音频文件不存在或为空")
        }
        val started = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            previewPlayer?.let { old ->
                runCatching { old.stop() }
                runCatching { old.release() }
            }
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setOnPreparedListener { player ->
                    runCatching {
                        player.start()
                        _isPreviewPlayingFlow.value = true
                        started.complete(Unit)
                    }.onFailure { err ->
                        started.completeExceptionally(err)
                    }
                }
                setOnCompletionListener { player ->
                    runCatching { player.release() }
                    if (previewPlayer === player) {
                        previewPlayer = null
                        _isPreviewPlayingFlow.value = false
                    }
                }
                setOnErrorListener { player, what, extra ->
                    runCatching { player.release() }
                    if (previewPlayer === player) {
                        previewPlayer = null
                        _isPreviewPlayingFlow.value = false
                    }
                    started.completeExceptionally(
                        IllegalStateException("MediaPlayer 播放异常 ($what/$extra)")
                    )
                    true
                }
            }
            try {
                FileInputStream(file).use { fis ->
                    mp.setDataSource(fis.fd, 0L, file.length())
                }
                previewPlayer = mp
                mp.prepareAsync()
            } catch (err: Throwable) {
                runCatching { mp.release() }
                previewPlayer = null
                _isPreviewPlayingFlow.value = false
                started.completeExceptionally(err)
            }
        }
        withTimeout(10_000L) { started.await() }
    }

    companion object {
        private const val AUDIOBOOK_CONTEXT_PREFIX = "audiobook:"

        @Volatile
        private var instance: AudiobookPlaybackLauncher? = null

        fun getInstance(context: Context): AudiobookPlaybackLauncher {
            return instance ?: synchronized(this) {
                instance ?: AudiobookPlaybackLauncher(context).also { instance = it }
            }
        }
    }
}
