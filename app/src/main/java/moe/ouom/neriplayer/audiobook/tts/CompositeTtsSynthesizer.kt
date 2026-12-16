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
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.OkHttpClient
import java.io.File

data class PreviewSynthesisResult(
    val audioFile: File?,
    val usedEngine: TtsEngineKind,
    val notice: String? = null,
    val spokeDirectly: Boolean = false
)

internal class CompositeTtsSynthesizer(
    context: Context,
    httpClient: OkHttpClient,
    voiceProfileProvider: (String) -> ImportedVoiceProfile? = { null }
) : TtsSynthesizer {
    private val edge = EdgeTtsSynthesizer(httpClient)
    private val google = GoogleTranslateTtsSynthesizer(httpClient)
    private val system = SystemAndroidTtsSynthesizer(context)
    private val custom = CustomHttpTtsSynthesizer(httpClient, voiceProfileProvider)

    override suspend fun synthesizeChapter(
        chapterTitle: String,
        paragraphs: List<String>,
        settings: AudiobookTtsSettings,
        outputDir: File,
        fileBaseName: String,
        onProgress: (Float) -> Unit
    ): SynthesizedAudioChapter {
        val candidates = candidateOrder(settings)
        var lastError: Throwable? = null
        for ((idx, kind) in candidates.withIndex()) {
            try {
                if (idx > 0) {
                    NPLogger.w("NERI-AudiobookTTS", "Trying fallback TTS engine $kind after: ${lastError?.message}")
                }
                return synthesizerFor(kind).synthesizeChapter(
                    chapterTitle = chapterTitle,
                    paragraphs = paragraphs,
                    settings = settings,
                    outputDir = outputDir,
                    fileBaseName = fileBaseName,
                    onProgress = onProgress
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                NPLogger.w("NERI-AudiobookTTS", "TTS engine $kind failed for chapter: ${e.message}")
            }
        }
        throw (lastError ?: TtsSynthesisException("所有语音引擎均合成失败"))
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File {
        val result = synthesizePreviewWithFallback(previewText, settings, outputDir)
        return result.audioFile ?: throw TtsSynthesisException(result.notice ?: "试听合成失败")
    }

    suspend fun synthesizePreviewWithFallback(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): PreviewSynthesisResult {
        val candidates = candidateOrder(settings)
        var primaryError: Throwable? = null
        for ((idx, kind) in candidates.withIndex()) {
            try {
                val file = synthesizerFor(kind).synthesizePreview(previewText, settings, outputDir)
                val notice = if (idx > 0) {
                    buildFallbackNotice(settings.engine, kind, primaryError?.message)
                } else null
                return PreviewSynthesisResult(audioFile = file, usedEngine = kind, notice = notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (idx == 0) primaryError = e
                NPLogger.w("NERI-AudiobookTTS", "Preview engine $kind failed: ${e.message}")
            }
        }
        if (settings.fallbackToSystemOnError || settings.engine == TtsEngineKind.SYSTEM_ANDROID) {
            runCatching { system.speakDirectPreview(previewText, settings) }
                .onSuccess {
                    val notice = if (settings.engine == TtsEngineKind.SYSTEM_ANDROID) {
                        "已通过系统 TTS 直接朗读试听"
                    } else {
                        buildFallbackNotice(settings.engine, TtsEngineKind.SYSTEM_ANDROID, primaryError?.message)
                    }
                    return PreviewSynthesisResult(
                        audioFile = null,
                        usedEngine = TtsEngineKind.SYSTEM_ANDROID,
                        notice = notice,
                        spokeDirectly = true
                    )
                }
        }
        throw (primaryError ?: TtsSynthesisException("语音试听失败"))
    }

    suspend fun speakDirectSystemPreview(previewText: String, settings: AudiobookTtsSettings) {
        system.speakDirectPreview(previewText, settings)
    }

    fun stopDirectSystemPreview() {
        system.stopSpeaking()
    }

    suspend fun querySystemEngines(): List<SystemTtsEngineInfo> = system.queryInstalledEngines()

    suspend fun querySystemVoices(enginePackage: String = ""): List<SystemTtsVoiceInfo> =
        system.queryInstalledChineseVoices(enginePackage)

    private fun candidateOrder(settings: AudiobookTtsSettings): List<TtsEngineKind> {
        if (!settings.fallbackToSystemOnError) return listOf(settings.engine)
        return when (settings.engine) {
            TtsEngineKind.EDGE_NEURAL -> listOf(
                TtsEngineKind.EDGE_NEURAL,
                TtsEngineKind.GOOGLE_FREE,
                TtsEngineKind.SYSTEM_ANDROID
            )
            TtsEngineKind.GOOGLE_FREE -> listOf(
                TtsEngineKind.GOOGLE_FREE,
                TtsEngineKind.SYSTEM_ANDROID
            )
            TtsEngineKind.CUSTOM_HTTP -> listOf(
                TtsEngineKind.CUSTOM_HTTP,
                TtsEngineKind.SYSTEM_ANDROID
            )
            TtsEngineKind.SYSTEM_ANDROID -> listOf(TtsEngineKind.SYSTEM_ANDROID)
        }
    }

    private fun synthesizerFor(kind: TtsEngineKind): TtsSynthesizer = when (kind) {
        TtsEngineKind.EDGE_NEURAL -> edge
        TtsEngineKind.GOOGLE_FREE -> google
        TtsEngineKind.SYSTEM_ANDROID -> system
        TtsEngineKind.CUSTOM_HTTP -> custom
    }

    private fun buildFallbackNotice(
        requested: TtsEngineKind,
        used: TtsEngineKind,
        reason: String?
    ): String {
        val targetLabel = when (used) {
            TtsEngineKind.GOOGLE_FREE -> "Google 免配置在线音色"
            TtsEngineKind.SYSTEM_ANDROID -> "系统离线 TTS"
            TtsEngineKind.EDGE_NEURAL -> "微软 Edge 音色"
            TtsEngineKind.CUSTOM_HTTP -> "自定义 HTTP"
        }
        val shortReason = reason?.take(60).orEmpty()
        return if (shortReason.isNotBlank()) {
            "${requested.name} 暂不可用（$shortReason），已自动切换为 $targetLabel"
        } else {
            "主引擎暂不可用，已自动切换为 $targetLabel"
        }
    }
}
