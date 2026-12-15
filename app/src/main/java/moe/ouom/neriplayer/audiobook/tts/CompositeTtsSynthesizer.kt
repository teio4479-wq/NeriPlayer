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
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.OkHttpClient
import java.io.File

internal class CompositeTtsSynthesizer(
    context: Context,
    httpClient: OkHttpClient
) : TtsSynthesizer {
    private val edge = EdgeTtsSynthesizer(httpClient)
    private val system = SystemAndroidTtsSynthesizer(context)
    private val custom = CustomHttpTtsSynthesizer(httpClient)

    override suspend fun synthesizeChapter(
        chapterTitle: String,
        paragraphs: List<String>,
        settings: AudiobookTtsSettings,
        outputDir: File,
        fileBaseName: String,
        onProgress: (Float) -> Unit
    ): SynthesizedAudioChapter {
        val primary = synthesizerFor(settings.engine)
        return try {
            primary.synthesizeChapter(chapterTitle, paragraphs, settings, outputDir, fileBaseName, onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (settings.engine != TtsEngineKind.SYSTEM_ANDROID && settings.fallbackToSystemOnError) {
                NPLogger.w("NERI-AudiobookTTS", "Primary TTS failed, falling back to System TTS: ${e.message}")
                system.synthesizeChapter(chapterTitle, paragraphs, settings, outputDir, fileBaseName, onProgress)
            } else {
                throw e
            }
        }
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = synthesizerFor(settings.engine).synthesizePreview(previewText, settings, outputDir)

    suspend fun querySystemVoices(): List<SystemTtsVoiceInfo> = system.queryInstalledChineseVoices()

    private fun synthesizerFor(kind: TtsEngineKind): TtsSynthesizer = when (kind) {
        TtsEngineKind.EDGE_NEURAL -> edge
        TtsEngineKind.SYSTEM_ANDROID -> system
        TtsEngineKind.CUSTOM_HTTP -> custom
    }
}
