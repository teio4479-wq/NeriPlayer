package moe.ouom.neriplayer.audiobook.storage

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
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.audiobook.schema.CustomHttpPreset
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceKind
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

internal object AudiobookVoiceConfigParser {
    private const val MAX_PACK_BYTES = 1024 * 1024

    fun parseJsonProfiles(
        rawJson: String,
        nowMs: Long = System.currentTimeMillis(),
        idGenerator: () -> String = { "voice_" + UUID.randomUUID().toString().replace("-", "").take(10) }
    ): List<ImportedVoiceProfile> {
        val trimmed = rawJson.trim().removePrefix("\uFEFF")
        require(trimmed.isNotEmpty()) { "音色配置 JSON 内容为空" }
        require(trimmed.toByteArray(StandardCharsets.UTF_8).size <= MAX_PACK_BYTES) {
            "音色配置 JSON 体积过大（上限 1 MB）"
        }
        val token = JSONTokener(trimmed).nextValue()
        val objects = when (token) {
            is JSONObject -> {
                val nested = token.optJSONArray("voices") ?: token.optJSONArray("profiles")
                if (nested != null) {
                    (0 until nested.length()).mapNotNull { nested.optJSONObject(it) }
                } else {
                    listOf(token)
                }
            }
            is JSONArray -> (0 until token.length()).mapNotNull { token.optJSONObject(it) }
            else -> throw IllegalArgumentException("无法识别的 JSON 根格式，请提供对象或数组")
        }
        val parsed = objects.mapIndexedNotNull { index, obj ->
            parseSingleObject(obj, index, nowMs, idGenerator)
        }
        require(parsed.isNotEmpty()) { "JSON 中未包含有效音色配置（至少需要名称或接口地址）" }
        return parsed
    }

    private fun parseSingleObject(
        obj: JSONObject,
        index: Int,
        nowMs: Long,
        idGenerator: () -> String
    ): ImportedVoiceProfile? {
        val endpoint = firstNonBlank(obj, "endpointUrl", "endpoint", "url", "apiUrl")
        val voice = firstNonBlank(obj, "voiceIdOrSpeaker", "voice", "speaker", "reference_id", "voiceId")
        val name = firstNonBlank(obj, "name", "title", "displayName")
            .ifBlank { voice }
            .ifBlank { if (endpoint.isNotBlank()) "导入音色 ${index + 1}" else "" }
        if (name.isBlank() && endpoint.isBlank()) return null

        val presetRaw = firstNonBlank(obj, "apiPreset", "preset", "engine")
        val preset = parsePreset(presetRaw)
        val kindRaw = firstNonBlank(obj, "kind")
        val kind = if (kindRaw.equals("REFERENCE_AUDIO", ignoreCase = true)) {
            ImportedVoiceKind.REFERENCE_AUDIO
        } else {
            ImportedVoiceKind.API_VOICE_PACK
        }
        return ImportedVoiceProfile(
            id = firstNonBlank(obj, "id").ifBlank { idGenerator() },
            name = name,
            kind = kind,
            description = firstNonBlank(obj, "description", "desc", "style"),
            referenceAudioPath = firstNonBlank(obj, "referenceAudioPath"),
            referencePromptText = firstNonBlank(obj, "referencePromptText", "promptText", "refText"),
            apiPreset = preset,
            endpointUrl = endpoint,
            apiKey = firstNonBlank(obj, "apiKey", "key", "token"),
            model = firstNonBlank(obj, "model"),
            voiceIdOrSpeaker = voice,
            headersRaw = firstNonBlank(obj, "headersRaw", "headers"),
            bodyTemplate = firstNonBlank(obj, "bodyTemplate", "template"),
            audioFormat = firstNonBlank(obj, "audioFormat", "format").ifBlank { "mp3" },
            createdAtMs = nowMs + index
        )
    }

    private fun parsePreset(raw: String): CustomHttpPreset {
        val normalized = raw.trim().uppercase(Locale.ROOT)
        return when {
            normalized.contains("FISH") -> CustomHttpPreset.FISH_SPEECH
            normalized.contains("SOVITS") -> CustomHttpPreset.GPT_SOVITS
            normalized.contains("SILICON") || normalized.contains("COSY") -> CustomHttpPreset.SILICONFLOW_COSYVOICE
            normalized.contains("GET") -> CustomHttpPreset.GENERIC_GET
            normalized.contains("GENERIC") || normalized.contains("JSON") -> CustomHttpPreset.GENERIC_JSON_POST
            normalized.contains("OPENAI") -> CustomHttpPreset.OPENAI_COMPATIBLE
            else -> CustomHttpPreset.FISH_SPEECH
        }
    }

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)?.toString()?.trim().orEmpty()
            if (value.isNotEmpty() && value != "null") return value
        }
        return ""
    }
}

class AudiobookVoiceLibraryRepository(context: Context) {
    private val appContext = context.applicationContext
    private val ioMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val voicesDir = File(appContext.filesDir, "audiobooks/voices").apply { mkdirs() }
    private val samplesDir = File(voicesDir, "samples").apply { mkdirs() }
    private val profilesFile = File(voicesDir, "profiles.json")

    private val _profilesFlow = MutableStateFlow(loadFromDisk())
    val profilesFlow: StateFlow<List<ImportedVoiceProfile>> = _profilesFlow.asStateFlow()

    fun currentProfiles(): List<ImportedVoiceProfile> = _profilesFlow.value

    fun findProfile(profileId: String): ImportedVoiceProfile? {
        if (profileId.isBlank()) return null
        return _profilesFlow.value.firstOrNull { it.id == profileId }
    }

    suspend fun importReferenceAudio(
        uri: Uri,
        name: String,
        promptText: String,
        preset: CustomHttpPreset,
        endpointUrl: String,
        apiKey: String,
        model: String,
        voiceIdOrSpeaker: String = "",
        audioFormat: String = "mp3",
        description: String = ""
    ): ImportedVoiceProfile = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifBlank { "我的声音样本" }
        val id = "voice_" + UUID.randomUUID().toString().replace("-", "").take(10)
        val ext = guessAudioExtension(uri)
        val targetFile = File(samplesDir, "$id.$ext")
        try {
            copyBoundedAudio(uri, targetFile, MAX_REFERENCE_AUDIO_BYTES)
        } catch (t: Throwable) {
            targetFile.delete()
            throw t
        }
        val profile = ImportedVoiceProfile(
            id = id,
            name = cleanName,
            kind = ImportedVoiceKind.REFERENCE_AUDIO,
            description = description.trim().ifBlank { "本地参考音频样本" },
            referenceAudioPath = targetFile.absolutePath,
            referencePromptText = promptText.trim(),
            apiPreset = preset,
            endpointUrl = endpointUrl.trim(),
            apiKey = apiKey.trim(),
            model = model.trim(),
            voiceIdOrSpeaker = voiceIdOrSpeaker.trim(),
            audioFormat = audioFormat.trim().ifBlank { "mp3" },
            createdAtMs = System.currentTimeMillis()
        )
        ioMutex.withLock {
            val updated = listOf(profile) + _profilesFlow.value
            persist(updated)
        }
        profile
    }

    suspend fun importVoicePackFromJsonUri(uri: Uri): List<ImportedVoiceProfile> = withContext(Dispatchers.IO) {
        val text = appContext.contentResolver.openInputStream(uri)?.use { stream ->
            val buf = ByteArray(1024 * 1024 + 1)
            val read = stream.readNBytesCompat(buf)
            if (read >= buf.size) {
                throw IllegalArgumentException("JSON 配置文件超过 1 MB 上限")
            }
            String(buf, 0, read, StandardCharsets.UTF_8)
        } ?: throw IllegalStateException("无法读取所选 JSON 音色配置文件")

        val imported = AudiobookVoiceConfigParser.parseJsonProfiles(text).map { profile ->
            profile.copy(id = "voice_" + UUID.randomUUID().toString().replace("-", "").take(10))
        }
        ioMutex.withLock {
            val updated = imported + _profilesFlow.value
            persist(updated)
        }
        imported
    }

    suspend fun saveOrUpdateProfile(profile: ImportedVoiceProfile): ImportedVoiceProfile = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val existingIndex = _profilesFlow.value.indexOfFirst { it.id == profile.id }
            val updated = if (existingIndex >= 0) {
                _profilesFlow.value.toMutableList().apply { set(existingIndex, profile) }
            } else {
                listOf(profile) + _profilesFlow.value
            }
            persist(updated)
        }
        profile
    }

    suspend fun deleteProfile(profileId: String) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val target = _profilesFlow.value.firstOrNull { it.id == profileId }
            val updated = _profilesFlow.value.filterNot { it.id == profileId }
            persist(updated)
            val samplePath = target?.referenceAudioPath.orEmpty()
            if (samplePath.isNotBlank()) {
                val sampleFile = File(samplePath)
                if (sampleFile.parentFile?.absolutePath == samplesDir.absolutePath) {
                    runCatching { sampleFile.delete() }
                }
            }
        }
    }

    private fun copyBoundedAudio(uri: Uri, targetFile: File, maxBytes: Long) {
        val stream = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("无法打开参考音频文件")
        stream.use { input ->
            FileOutputStream(targetFile).use { output ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count <= 0) break
                    total += count
                    if (total > maxBytes) {
                        throw IllegalArgumentException("参考音频过大（请控制在 10 MB / 3~30 秒以内）")
                    }
                    output.write(buffer, 0, count)
                }
                if (total <= 0L) {
                    throw IllegalArgumentException("参考音频文件为空")
                }
                output.flush()
            }
        }
    }

    private fun java.io.InputStream.readNBytesCompat(dest: ByteArray): Int {
        var offset = 0
        while (offset < dest.size) {
            val read = read(dest, offset, dest.size - offset)
            if (read <= 0) break
            offset += read
        }
        return offset
    }

    private fun guessAudioExtension(uri: Uri): String {
        val mime = appContext.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        val rawName = uri.lastPathSegment.orEmpty().lowercase(Locale.ROOT)
        return when {
            mime.contains("wav") || rawName.endsWith(".wav") -> "wav"
            mime.contains("ogg") || rawName.endsWith(".ogg") -> "ogg"
            mime.contains("flac") || rawName.endsWith(".flac") -> "flac"
            mime.contains("mp4") || mime.contains("m4a") || rawName.endsWith(".m4a") -> "m4a"
            else -> "mp3"
        }
    }

    private fun loadFromDisk(): List<ImportedVoiceProfile> {
        if (!profilesFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ImportedVoiceProfile>>(profilesFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<ImportedVoiceProfile>) {
        val tempFile = File(voicesDir, "profiles.json.tmp")
        tempFile.writeText(json.encodeToString(list))
        if (profilesFile.exists()) profilesFile.delete()
        if (!tempFile.renameTo(profilesFile)) {
            tempFile.copyTo(profilesFile, overwrite = true)
            tempFile.delete()
        }
        _profilesFlow.value = list
    }

    private companion object {
        const val MAX_REFERENCE_AUDIO_BYTES = 10L * 1024L * 1024L
    }
}
