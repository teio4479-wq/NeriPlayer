package moe.ouom.neriplayer.ui.screen.audiobook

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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.playback.AudiobookPlaybackLauncher
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.CustomHttpPreset
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCatalog
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.audiobook.tts.SystemTtsVoiceInfo
import moe.ouom.neriplayer.common.format.formatFileSize
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet

private data class SheetPreviewFeedback(
    val message: String,
    val isError: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudiobookTtsSettingsSheet(
    launcher: AudiobookPlaybackLauncher,
    currentSettings: AudiobookTtsSettings,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var draft by remember(currentSettings) { mutableStateOf(currentSettings) }
    var systemVoices by remember { mutableStateOf<List<SystemTtsVoiceInfo>>(emptyList()) }
    var isPreviewing by remember { mutableStateOf(false) }
    var previewFeedback by remember { mutableStateOf<SheetPreviewFeedback?>(null) }
    var cacheBytes by remember { mutableStateOf(launcher.repository.calculateCacheSizeBytes()) }
    val isPlayingAudio by launcher.isPreviewPlayingFlow.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        systemVoices = launcher.querySystemVoices()
    }

    fun triggerPreview(settingsToTest: AudiobookTtsSettings) {
        scope.launch {
            isPreviewing = true
            previewFeedback = SheetPreviewFeedback(
                context.getString(AppR.string.audiobook_tts_preview_synthesizing)
            )
            runCatching {
                launcher.previewVoice(settingsToTest)
            }.onSuccess { result ->
                previewFeedback = SheetPreviewFeedback(
                    message = result.notice ?: context.getString(AppR.string.audiobook_tts_preview_success)
                )
            }.onFailure { err ->
                previewFeedback = SheetPreviewFeedback(
                    message = context.getString(AppR.string.audiobook_tts_preview_failed, err.message ?: "Error"),
                    isError = true
                )
            }
            isPreviewing = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            launcher.stopPreview()
            onDismiss()
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_settings_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            PreviewStatusBanner(
                isSynthesizing = isPreviewing,
                isPlaying = isPlayingAudio,
                feedback = previewFeedback,
                onStop = { launcher.stopPreview() }
            )

            EngineSelectorRow(
                selected = draft.engine,
                onSelect = { draft = draft.copy(engine = it) }
            )

            when (draft.engine) {
                TtsEngineKind.EDGE_NEURAL -> EdgeVoicesSection(
                    selectedVoiceId = draft.edgeVoiceId,
                    isPreviewing = isPreviewing,
                    onSelectVoice = { draft = draft.copy(edgeVoiceId = it) },
                    onPreviewVoice = { voiceId ->
                        val updated = draft.copy(engine = TtsEngineKind.EDGE_NEURAL, edgeVoiceId = voiceId)
                        draft = updated
                        triggerPreview(updated)
                    }
                )
                TtsEngineKind.GOOGLE_FREE -> GoogleFreeSection(
                    isPreviewing = isPreviewing,
                    onPreview = { triggerPreview(draft.copy(engine = TtsEngineKind.GOOGLE_FREE)) }
                )
                TtsEngineKind.SYSTEM_ANDROID -> SystemVoicesSection(
                    voices = systemVoices,
                    selectedVoiceName = draft.systemVoiceName,
                    isPreviewing = isPreviewing,
                    onSelectVoice = { draft = draft.copy(systemVoiceName = it) },
                    onPreview = { triggerPreview(draft) }
                )
                TtsEngineKind.CUSTOM_HTTP -> CustomHttpConfigSection(
                    settings = draft,
                    isPreviewing = isPreviewing,
                    onUpdate = { draft = it },
                    onPreview = { triggerPreview(draft) }
                )
            }

            HorizontalDivider()
            SpeechSlidersSection(settings = draft, onUpdate = { draft = it })
            TtsSwitchAndCacheSection(
                settings = draft,
                cacheBytes = cacheBytes,
                onUpdate = { draft = it },
                onClearCache = {
                    scope.launch {
                        launcher.repository.clearAudioCache()
                        cacheBytes = 0L
                        val msg = context.getString(AppR.string.audiobook_tts_cache_cleared)
                        previewFeedback = SheetPreviewFeedback(msg)
                        onMessage(msg)
                    }
                }
            )

            Button(
                onClick = {
                    launcher.stopPreview()
                    launcher.ttsPrefs.update { draft }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(AppR.string.audiobook_tts_save_close))
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PreviewStatusBanner(
    isSynthesizing: Boolean,
    isPlaying: Boolean,
    feedback: SheetPreviewFeedback?,
    onStop: () -> Unit
) {
    if (!isSynthesizing && !isPlaying && feedback == null) return
    val isError = feedback?.isError == true && !isSynthesizing && !isPlaying
    val containerColor = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        isPlaying || isSynthesizing -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    val displayText = when {
        isSynthesizing -> stringResource(AppR.string.audiobook_tts_preview_synthesizing)
        isPlaying -> feedback?.message ?: stringResource(AppR.string.audiobook_tts_preview_playing)
        else -> feedback?.message.orEmpty()
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isSynthesizing) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            Text(
                text = displayText,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f)
            )
            if (isPlaying) {
                TextButton(onClick = onStop) {
                    Text(stringResource(AppR.string.audiobook_tts_preview_stop))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EngineSelectorRow(
    selected: TtsEngineKind,
    onSelect: (TtsEngineKind) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(AppR.string.audiobook_tts_engine_label),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = selected == TtsEngineKind.EDGE_NEURAL,
                onClick = { onSelect(TtsEngineKind.EDGE_NEURAL) },
                label = { Text(stringResource(AppR.string.audiobook_tts_engine_edge)) }
            )
            FilterChip(
                selected = selected == TtsEngineKind.GOOGLE_FREE,
                onClick = { onSelect(TtsEngineKind.GOOGLE_FREE) },
                label = { Text(stringResource(AppR.string.audiobook_tts_engine_google)) }
            )
            FilterChip(
                selected = selected == TtsEngineKind.SYSTEM_ANDROID,
                onClick = { onSelect(TtsEngineKind.SYSTEM_ANDROID) },
                label = { Text(stringResource(AppR.string.audiobook_tts_engine_system)) }
            )
            FilterChip(
                selected = selected == TtsEngineKind.CUSTOM_HTTP,
                onClick = { onSelect(TtsEngineKind.CUSTOM_HTTP) },
                label = { Text(stringResource(AppR.string.audiobook_tts_engine_custom)) }
            )
        }
    }
}

@Composable
private fun GoogleFreeSection(
    isPreviewing: Boolean,
    onPreview: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_google_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(enabled = !isPreviewing, onClick = onPreview) {
                Text(stringResource(AppR.string.audiobook_tts_preview_btn))
            }
        }
    }
}

@Composable
private fun EdgeVoicesSection(
    selectedVoiceId: String,
    isPreviewing: Boolean,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        EdgeVoiceCatalog.classicPresets.forEach { preset ->
            val isSelected = preset.id == selectedVoiceId
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectVoice(preset.id) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = isSelected, onClick = { onSelectVoice(preset.id) })
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${preset.displayName} · ${preset.genderLabel}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = preset.styleDesc,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        enabled = !isPreviewing,
                        onClick = { onPreviewVoice(preset.id) }
                    ) {
                        Text(stringResource(AppR.string.audiobook_tts_preview_btn))
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemVoicesSection(
    voices: List<SystemTtsVoiceInfo>,
    selectedVoiceName: String,
    isPreviewing: Boolean,
    onSelectVoice: (String) -> Unit,
    onPreview: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_system_voices_title),
                style = MaterialTheme.typography.labelLarge
            )
            OutlinedButton(enabled = !isPreviewing, onClick = onPreview) {
                Text(stringResource(AppR.string.audiobook_tts_preview_btn))
            }
        }
        if (voices.isEmpty()) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_system_voices_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            voices.forEach { voice ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectVoice(voice.name) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = voice.name == selectedVoiceName,
                        onClick = { onSelectVoice(voice.name) }
                    )
                    Column {
                        Text(voice.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            voice.localeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomHttpConfigSection(
    settings: AudiobookTtsSettings,
    isPreviewing: Boolean,
    onUpdate: (AudiobookTtsSettings) -> Unit,
    onPreview: () -> Unit
) {
    val cfg = settings.customHttp
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(AppR.string.audiobook_tts_custom_preset_label),
            style = MaterialTheme.typography.labelLarge
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = cfg.preset == CustomHttpPreset.OPENAI_COMPATIBLE,
                onClick = { onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.OPENAI_COMPATIBLE))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_openai)) }
            )
            FilterChip(
                selected = cfg.preset == CustomHttpPreset.GENERIC_JSON_POST,
                onClick = { onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.GENERIC_JSON_POST))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_post)) }
            )
            FilterChip(
                selected = cfg.preset == CustomHttpPreset.GENERIC_GET,
                onClick = { onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.GENERIC_GET))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_get)) }
            )
        }
        OutlinedTextField(
            value = cfg.endpointUrl,
            onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(endpointUrl = it))) },
            label = { Text(stringResource(AppR.string.audiobook_tts_custom_endpoint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = cfg.apiKey,
            onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(apiKey = it))) },
            label = { Text(stringResource(AppR.string.audiobook_tts_custom_apikey)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = cfg.model,
                onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(model = it))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_model)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = cfg.voice,
                onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(voice = it))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_voice)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedTextField(
            value = cfg.headersRaw,
            onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(headersRaw = it))) },
            label = { Text(stringResource(AppR.string.audiobook_tts_custom_headers)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )
        if (cfg.preset == CustomHttpPreset.GENERIC_JSON_POST) {
            OutlinedTextField(
                value = cfg.bodyTemplate,
                onValueChange = { onUpdate(settings.copy(customHttp = cfg.copy(bodyTemplate = it))) },
                label = { Text(stringResource(AppR.string.audiobook_tts_custom_body)) },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }
        OutlinedButton(enabled = !isPreviewing, onClick = onPreview) {
            Text(stringResource(AppR.string.audiobook_tts_preview_btn))
        }
    }
}

@Composable
private fun SpeechSlidersSection(
    settings: AudiobookTtsSettings,
    onUpdate: (AudiobookTtsSettings) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(AppR.string.audiobook_tts_speech_rate, settings.speechRate),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = settings.speechRate,
            onValueChange = { onUpdate(settings.copy(speechRate = it)) },
            valueRange = 0.5f..2.0f
        )
        Text(
            text = stringResource(AppR.string.audiobook_tts_pitch, settings.pitch),
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = settings.pitch,
            onValueChange = { onUpdate(settings.copy(pitch = it)) },
            valueRange = 0.5f..1.5f
        )
    }
}

@Composable
private fun TtsSwitchAndCacheSection(
    settings: AudiobookTtsSettings,
    cacheBytes: Long,
    onUpdate: (AudiobookTtsSettings) -> Unit,
    onClearCache: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_fallback_switch),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = settings.fallbackToSystemOnError,
                onCheckedChange = { onUpdate(settings.copy(fallbackToSystemOnError = it)) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_presynth_switch),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = settings.preSynthesizeNextChapter,
                onCheckedChange = { onUpdate(settings.copy(preSynthesizeNextChapter = it)) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(AppR.string.audiobook_tts_cache_size, formatFileSize(cacheBytes)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onClearCache) {
                Text(stringResource(AppR.string.audiobook_tts_clear_cache))
            }
        }
    }
}
