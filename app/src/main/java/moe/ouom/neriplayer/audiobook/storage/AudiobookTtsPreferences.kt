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
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings

class AudiobookTtsPreferences(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _settingsFlow = MutableStateFlow(readSettings())
    val settingsFlow: StateFlow<AudiobookTtsSettings> = _settingsFlow.asStateFlow()

    fun current(): AudiobookTtsSettings = _settingsFlow.value

    fun update(transform: (AudiobookTtsSettings) -> AudiobookTtsSettings) {
        val next = transform(_settingsFlow.value)
        _settingsFlow.value = next
        prefs.edit {
            putString(KEY_SETTINGS_JSON, json.encodeToString(next))
        }
    }

    private fun readSettings(): AudiobookTtsSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return AudiobookTtsSettings()
        return runCatching {
            json.decodeFromString<AudiobookTtsSettings>(raw)
        }.getOrDefault(AudiobookTtsSettings())
    }

    companion object {
        private const val PREFS_NAME = "audiobook_tts_preferences"
        private const val KEY_SETTINGS_JSON = "tts_settings_json"
    }
}
