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

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.audiobook.audio.AudioSegmentMerger
import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.CustomHttpPreset
import moe.ouom.neriplayer.audiobook.schema.CustomHttpTtsConfig
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

internal class CustomHttpTtsSynthesizer(
    private val httpClient: OkHttpClient,
    private val voiceProfileProvider: (String) -> ImportedVoiceProfile? = { null }
) : TtsSynthesizer {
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
        val chunks = LrcTimelineBuilder.splitIntoSynthesisChunks(allParagraphs, maxCharsPerChunk = 360)
        if (chunks.isEmpty()) throw TtsSynthesisException("章节正文为空")

        val mp3Segments = mutableListOf<ByteArray>()
        val wavTempFiles = mutableListOf<File>()
        val timedLines = mutableListOf<TimedTextLine>()
        var elapsedMs = 0L
        var detectedWav = false
        val tempDir = File(outputDir, "tmp_http_$fileBaseName").apply { mkdirs() }

        try {
            chunks.forEachIndexed { idx, chunk ->
                val (audioBytes, isWav) = requestAudioChunk(chunk.combinedText, settings)
                if (idx == 0) detectedWav = isWav
                val ext = if (detectedWav) "wav" else "mp3"
                val segFile = File(tempDir, "seg_$idx.$ext")
                segFile.writeBytes(audioBytes)
                val durMs = AudioSegmentMerger.probeDurationMs(segFile, fallbackBitrateKbps = 64)
                    .coerceAtLeast(300L)
                if (detectedWav) {
                    wavTempFiles += segFile
                } else {
                    mp3Segments += audioBytes
                    segFile.delete()
                }
                timedLines += LrcTimelineBuilder.distributeChunkTimeline(chunk.lines, elapsedMs, durMs)
                elapsedMs += durMs
                onProgress((idx + 1).toFloat() / chunks.size.toFloat())
            }

            val ext = if (detectedWav) "wav" else "mp3"
            val mime = if (detectedWav) "audio/wav" else "audio/mpeg"
            val finalFile = File(outputDir, "$fileBaseName.$ext")
            val totalDurationMs = if (detectedWav) {
                AudioSegmentMerger.mergeWavSegments(wavTempFiles, finalFile).coerceAtLeast(elapsedMs)
            } else {
                AudioSegmentMerger.mergeMp3Segments(mp3Segments, finalFile)
                AudioSegmentMerger.probeDurationMs(finalFile, fallbackBitrateKbps = 64).coerceAtLeast(elapsedMs)
            }
            SynthesizedAudioChapter(
                audioFile = finalFile,
                mimeType = mime,
                durationMs = totalDurationMs,
                lrcText = LrcTimelineBuilder.buildFromTimedLines(timedLines)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    override suspend fun synthesizePreview(
        previewText: String,
        settings: AudiobookTtsSettings,
        outputDir: File
    ): File = withContext(Dispatchers.IO) {
        val (bytes, isWav) = requestAudioChunk(previewText, settings)
        outputDir.mkdirs()
        val ext = if (isWav) "wav" else "mp3"
        val file = File(outputDir, "preview_custom_${System.currentTimeMillis()}.$ext")
        file.writeBytes(bytes)
        file
    }

    private data class ResolvedCustomConfig(
        val config: CustomHttpTtsConfig,
        val refAudioBase64: String,
        val refPromptText: String,
        val profileName: String
    )

    private fun resolveCustomConfig(settings: AudiobookTtsSettings): ResolvedCustomConfig {
        val base = settings.customHttp
        val profile = voiceProfileProvider(settings.selectedImportedVoiceId)
        if (profile == null) {
            return ResolvedCustomConfig(
                config = base,
                refAudioBase64 = "",
                refPromptText = "",
                profileName = ""
            )
        }
        val merged = CustomHttpTtsConfig(
            preset = profile.apiPreset,
            endpointUrl = profile.endpointUrl.ifBlank { base.endpointUrl },
            apiKey = profile.apiKey.ifBlank { base.apiKey },
            model = profile.model.ifBlank { base.model },
            voice = profile.voiceIdOrSpeaker.ifBlank { base.voice },
            headersRaw = profile.headersRaw.ifBlank { base.headersRaw },
            bodyTemplate = profile.bodyTemplate.ifBlank { base.bodyTemplate },
            audioFormat = profile.audioFormat.ifBlank { base.audioFormat }
        )
        val refBytes = profile.referenceAudioPath
            .takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.exists() && it.length() in 1L..(10L * 1024L * 1024L) }
            ?.let { runCatching { it.readBytes() }.getOrNull() }
        val refBase64 = if (refBytes != null && refBytes.isNotEmpty()) {
            Base64.encodeToString(refBytes, Base64.NO_WRAP)
        } else {
            ""
        }
        return ResolvedCustomConfig(
            config = merged,
            refAudioBase64 = refBase64,
            refPromptText = profile.referencePromptText,
            profileName = profile.name
        )
    }

    private fun requestAudioChunk(text: String, settings: AudiobookTtsSettings): Pair<ByteArray, Boolean> {
        val resolved = resolveCustomConfig(settings)
        val cfg = resolved.config
        val endpoint = cfg.endpointUrl.trim()
        if (endpoint.isBlank()) {
            val msg = if (resolved.profileName.isNotBlank()) {
                "音色「${resolved.profileName}」尚未配置语音克隆 API 地址，请先填写或改用第三方离线语音引擎"
            } else {
                "请先在 AI 音色设置中填写自定义音色接口地址"
            }
            throw TtsSynthesisException(msg)
        }
        val request = buildHttpRequest(endpoint, text, settings, resolved)
        httpClient.newCall(request).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                val msg = bytes.decodeToString().take(160)
                throw TtsSynthesisException("HTTP ${response.code}: $msg")
            }
            if (bytes.isEmpty()) {
                throw TtsSynthesisException("自定义 TTS 接口返回空音频")
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (!GoogleTranslateTtsSynthesizer.isValidAudioPayload(contentType, bytes)) {
                throw TtsSynthesisException("接口返回了网页或错误文本而非有效音频 ($contentType)")
            }
            val isWav = contentType.contains("wav") ||
                (bytes.size >= 4 && String(bytes, 0, 4) == "RIFF")
            return bytes to isWav
        }
    }

    private fun buildHttpRequest(
        endpoint: String,
        text: String,
        settings: AudiobookTtsSettings,
        resolved: ResolvedCustomConfig
    ): Request {
        val cfg = resolved.config
        val builder = Request.Builder()
        parseCustomHeaders(cfg.headersRaw).forEach { (k, v) -> builder.header(k, v) }
        if (cfg.apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${cfg.apiKey.trim()}")
        }
        val jsonType = "application/json; charset=utf-8".toMediaType()
        val format = cfg.audioFormat.ifBlank { "mp3" }
        val speed = settings.speechRate.coerceIn(0.5f, 2.0f).toDouble()
        when (cfg.preset) {
            CustomHttpPreset.OPENAI_COMPATIBLE -> {
                val json = JSONObject().apply {
                    put("model", cfg.model.ifBlank { "tts-1" })
                    put("input", text)
                    put("voice", cfg.voice.ifBlank { "alloy" })
                    put("speed", speed)
                    put("response_format", format)
                }
                builder.url(endpoint).post(json.toString().toRequestBody(jsonType))
            }
            CustomHttpPreset.FISH_SPEECH -> {
                val json = JSONObject().apply {
                    put("text", text)
                    put("format", format)
                    if (cfg.voice.isNotBlank()) put("reference_id", cfg.voice)
                    if (resolved.refAudioBase64.isNotBlank()) {
                        val refObj = JSONObject().apply {
                            put("audio", resolved.refAudioBase64)
                            if (resolved.refPromptText.isNotBlank()) put("text", resolved.refPromptText)
                        }
                        put("references", JSONArray().put(refObj))
                    }
                    put("normalize", true)
                }
                builder.url(endpoint).post(json.toString().toRequestBody(jsonType))
            }
            CustomHttpPreset.GPT_SOVITS -> {
                val json = JSONObject().apply {
                    put("text", text)
                    put("text_lang", "zh")
                    put("media_type", format)
                    put("speed_factor", speed)
                    if (cfg.voice.isNotBlank()) put("ref_audio_path", cfg.voice)
                    if (resolved.refPromptText.isNotBlank()) {
                        put("prompt_text", resolved.refPromptText)
                        put("prompt_lang", "zh")
                    }
                    if (resolved.refAudioBase64.isNotBlank()) {
                        put("refer_wav_base64", resolved.refAudioBase64)
                    }
                }
                builder.url(endpoint).post(json.toString().toRequestBody(jsonType))
            }
            CustomHttpPreset.SILICONFLOW_COSYVOICE -> {
                val json = JSONObject().apply {
                    put("model", cfg.model.ifBlank { "FunAudioLLM/CosyVoice2-0.5B" })
                    put("input", text)
                    if (cfg.voice.isNotBlank()) put("voice", cfg.voice)
                    put("response_format", format)
                    put("speed", speed)
                    if (resolved.refAudioBase64.isNotBlank()) {
                        val refObj = JSONObject().apply {
                            put("audio", "data:audio/$format;base64,${resolved.refAudioBase64}")
                            if (resolved.refPromptText.isNotBlank()) put("text", resolved.refPromptText)
                        }
                        put("references", JSONArray().put(refObj))
                    }
                }
                builder.url(endpoint).post(json.toString().toRequestBody(jsonType))
            }
            CustomHttpPreset.GENERIC_JSON_POST -> {
                val template = cfg.bodyTemplate.ifBlank {
                    """{"text":{{json_text}},"voice":"{{voice}}","speed":{{speed}},"pitch":{{pitch}}}"""
                }
                val rendered = renderTemplate(template, text, settings, resolved)
                builder.url(endpoint).post(rendered.toRequestBody(jsonType))
            }
            CustomHttpPreset.GENERIC_GET -> {
                val url = renderGetUrl(endpoint, text, settings, cfg)
                builder.url(url).get()
            }
        }
        return builder.build()
    }

    private fun renderTemplate(
        template: String,
        text: String,
        settings: AudiobookTtsSettings,
        resolved: ResolvedCustomConfig
    ): String {
        val cfg = resolved.config
        val jsonQuoted = JSONObject.quote(text)
        val rawInner = jsonQuoted.removeSurrounding("\"")
        val refTextQuoted = JSONObject.quote(resolved.refPromptText)
        val refTextInner = refTextQuoted.removeSurrounding("\"")
        return template
            .replace("{{json_text}}", jsonQuoted)
            .replace("{{text}}", rawInner)
            .replace("{{voice}}", cfg.voice)
            .replace("{{model}}", cfg.model)
            .replace("{{audio_format}}", cfg.audioFormat.ifBlank { "mp3" })
            .replace("{{ref_audio_base64}}", resolved.refAudioBase64)
            .replace("{{json_ref_text}}", refTextQuoted)
            .replace("{{ref_text}}", refTextInner)
            .replace("{{speed}}", String.format(Locale.US, "%.2f", settings.speechRate))
            .replace("{{pitch}}", String.format(Locale.US, "%.2f", settings.pitch))
    }

    private fun renderGetUrl(
        endpoint: String,
        text: String,
        settings: AudiobookTtsSettings,
        cfg: CustomHttpTtsConfig
    ): String {
        val encodedText = URLEncoder.encode(text, StandardCharsets.UTF_8.name())
        val encodedVoice = URLEncoder.encode(cfg.voice, StandardCharsets.UTF_8.name())
        val speedStr = String.format(Locale.US, "%.2f", settings.speechRate)
        val pitchStr = String.format(Locale.US, "%.2f", settings.pitch)
        return if (endpoint.contains("{{text}}")) {
            endpoint
                .replace("{{text}}", encodedText)
                .replace("{{voice}}", encodedVoice)
                .replace("{{speed}}", speedStr)
                .replace("{{pitch}}", pitchStr)
        } else {
            val sep = if (endpoint.contains('?')) "&" else "?"
            "${endpoint}${sep}text=$encodedText&voice=$encodedVoice&speed=$speedStr"
        }
    }

    private fun parseCustomHeaders(raw: String): List<Pair<String, String>> =
        raw.lineSequence()
            .map { it.trim() }
            .filter { it.contains(':') }
            .mapNotNull { line ->
                val idx = line.indexOf(':')
                val name = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                if (name.isNotEmpty()) name to value else null
            }
            .toList()
}
