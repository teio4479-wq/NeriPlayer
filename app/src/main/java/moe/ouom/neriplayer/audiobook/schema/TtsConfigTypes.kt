package moe.ouom.neriplayer.audiobook.schema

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

import kotlinx.serialization.Serializable
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

@Serializable
enum class TtsEngineKind {
    EDGE_NEURAL,
    GOOGLE_FREE,
    SYSTEM_ANDROID,
    CUSTOM_HTTP
}

@Serializable
enum class CustomHttpPreset {
    OPENAI_COMPATIBLE,
    GENERIC_JSON_POST,
    GENERIC_GET
}

@Serializable
data class CustomHttpTtsConfig(
    val preset: CustomHttpPreset = CustomHttpPreset.OPENAI_COMPATIBLE,
    val endpointUrl: String = "",
    val apiKey: String = "",
    val model: String = "tts-1",
    val voice: String = "alloy",
    val headersRaw: String = "",
    val bodyTemplate: String = "",
    val audioFormat: String = "mp3"
)

@Serializable
data class AudiobookTtsSettings(
    val engine: TtsEngineKind = TtsEngineKind.EDGE_NEURAL,
    val edgeVoiceId: String = "zh-CN-YunxiNeural",
    val systemVoiceName: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val fallbackToSystemOnError: Boolean = true,
    val preSynthesizeNextChapter: Boolean = true,
    val customHttp: CustomHttpTtsConfig = CustomHttpTtsConfig()
)

fun AudiobookTtsSettings.cacheSignature(): String {
    val normalizedRate = String.format(Locale.US, "%.2f", speechRate.coerceIn(0.5f, 2.0f))
    val normalizedPitch = String.format(Locale.US, "%.2f", pitch.coerceIn(0.5f, 1.5f))
    val raw = buildString {
        append(engine.name).append('|')
        append(normalizedRate).append('|')
        append(normalizedPitch).append('|')
        when (engine) {
            TtsEngineKind.EDGE_NEURAL -> append(edgeVoiceId)
            TtsEngineKind.GOOGLE_FREE -> append(edgeVoiceId)
            TtsEngineKind.SYSTEM_ANDROID -> append(systemVoiceName)
            TtsEngineKind.CUSTOM_HTTP -> {
                append(customHttp.preset.name).append('|')
                append(customHttp.endpointUrl.trim()).append('|')
                append(customHttp.model.trim()).append('|')
                append(customHttp.voice.trim()).append('|')
                append(customHttp.bodyTemplate).append('|')
                append(customHttp.audioFormat)
            }
        }
    }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(StandardCharsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it) }
}
