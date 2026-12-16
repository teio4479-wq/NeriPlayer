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

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.playback.AudiobookPlaybackLauncher
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.CustomHttpPreset
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceKind
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudiobookCustomVoiceSection(
    launcher: AudiobookPlaybackLauncher,
    settings: AudiobookTtsSettings,
    importedProfiles: List<ImportedVoiceProfile>,
    isPreviewing: Boolean,
    onUpdate: (AudiobookTtsSettings) -> Unit,
    onPreview: (AudiobookTtsSettings) -> Unit,
    onFeedback: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingAudioUri by remember { mutableStateOf<Uri?>(null) }

    val refAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingAudioUri = uri
    }

    val jsonPackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                launcher.voiceLibrary.importVoicePackFromJsonUri(uri)
            }.onSuccess { added ->
                val first = added.firstOrNull()
                if (first != null) {
                    onUpdate(
                        settings.copy(
                            engine = TtsEngineKind.CUSTOM_HTTP,
                            selectedImportedVoiceId = first.id
                        )
                    )
                }
                onFeedback(
                    context.getString(AppR.string.audiobook_tts_import_voice_success, "${added.size} 个配置"),
                    false
                )
            }.onFailure { err ->
                onFeedback(
                    context.getString(AppR.string.audiobook_tts_import_voice_failed, err.message ?: "Error"),
                    true
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(AppR.string.audiobook_tts_custom_tab_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { refAudioLauncher.launch(arrayOf("audio/*", "*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(AppR.string.audiobook_tts_import_ref_audio), maxLines = 1)
            }
            OutlinedButton(
                onClick = { jsonPackLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(AppR.string.audiobook_tts_import_json_pack), maxLines = 1)
            }
        }

        ImportedVoiceListBlock(
            launcher = launcher,
            settings = settings,
            importedProfiles = importedProfiles,
            isPreviewing = isPreviewing,
            onUpdate = onUpdate,
            onPreview = onPreview,
            onFeedback = onFeedback
        )

        HorizontalDivider()
        CustomHttpFieldsBlock(
            settings = settings,
            isPreviewing = isPreviewing,
            onUpdate = onUpdate,
            onPreview = { onPreview(settings.copy(engine = TtsEngineKind.CUSTOM_HTTP)) }
        )
    }

    val pending = pendingAudioUri
    if (pending != null) {
        ImportReferenceAudioDialog(
            defaultConfig = settings.customHttp,
            onDismiss = { pendingAudioUri = null },
            onConfirm = { name, promptText, preset, endpointUrl, apiKey, model ->
                pendingAudioUri = null
                scope.launch {
                    runCatching {
                        launcher.voiceLibrary.importReferenceAudio(
                            uri = pending,
                            name = name,
                            promptText = promptText,
                            preset = preset,
                            endpointUrl = endpointUrl,
                            apiKey = apiKey,
                            model = model
                        )
                    }.onSuccess { profile ->
                        onUpdate(
                            settings.copy(
                                engine = TtsEngineKind.CUSTOM_HTTP,
                                selectedImportedVoiceId = profile.id
                            )
                        )
                        onFeedback(
                            context.getString(AppR.string.audiobook_tts_import_voice_success, profile.name),
                            false
                        )
                    }.onFailure { err ->
                        onFeedback(
                            context.getString(AppR.string.audiobook_tts_import_voice_failed, err.message ?: "Error"),
                            true
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun ImportedVoiceListBlock(
    launcher: AudiobookPlaybackLauncher,
    settings: AudiobookTtsSettings,
    importedProfiles: List<ImportedVoiceProfile>,
    isPreviewing: Boolean,
    onUpdate: (AudiobookTtsSettings) -> Unit,
    onPreview: (AudiobookTtsSettings) -> Unit,
    onFeedback: (String, Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    Text(
        text = stringResource(AppR.string.audiobook_tts_imported_list_title, importedProfiles.size),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium
    )
    if (importedProfiles.isEmpty()) {
        Text(
            text = stringResource(AppR.string.audiobook_tts_imported_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        importedProfiles.forEach { profile ->
            val isSelected = settings.selectedImportedVoiceId == profile.id
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onUpdate(
                            settings.copy(
                                engine = TtsEngineKind.CUSTOM_HTTP,
                                selectedImportedVoiceId = profile.id
                            )
                        )
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = {
                            onUpdate(
                                settings.copy(
                                    engine = TtsEngineKind.CUSTOM_HTTP,
                                    selectedImportedVoiceId = profile.id
                                )
                            )
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(profile.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        val kindLabel = if (profile.kind == ImportedVoiceKind.REFERENCE_AUDIO) {
                            "样本 · ${profile.apiPreset.name}"
                        } else {
                            "配置 · ${profile.apiPreset.name}"
                        }
                        Text(
                            text = profile.description.ifBlank { kindLabel },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    if (profile.referenceAudioPath.isNotBlank()) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    runCatching { launcher.playReferenceAudioClip(profile.referenceAudioPath) }
                                        .onFailure { onFeedback(it.message ?: "原声播放失败", true) }
                                }
                            }
                        ) {
                            Text(stringResource(AppR.string.audiobook_tts_play_sample))
                        }
                    }
                    TextButton(
                        enabled = !isPreviewing,
                        onClick = {
                            val updated = settings.copy(
                                engine = TtsEngineKind.CUSTOM_HTTP,
                                selectedImportedVoiceId = profile.id
                            )
                            onUpdate(updated)
                            onPreview(updated)
                        }
                    ) {
                        Text(stringResource(AppR.string.audiobook_tts_preview_btn))
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                launcher.voiceLibrary.deleteProfile(profile.id)
                                if (settings.selectedImportedVoiceId == profile.id) {
                                    onUpdate(settings.copy(selectedImportedVoiceId = ""))
                                }
                            }
                        }
                    ) {
                        Text(stringResource(AppR.string.audiobook_tts_delete_voice))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomHttpFieldsBlock(
    settings: AudiobookTtsSettings,
    isPreviewing: Boolean,
    onUpdate: (AudiobookTtsSettings) -> Unit,
    onPreview: () -> Unit
) {
    val cfg = settings.customHttp
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (settings.selectedImportedVoiceId.isNotBlank()) {
            OutlinedButton(onClick = { onUpdate(settings.copy(selectedImportedVoiceId = "")) }) {
                Text("切换为手动填写直连参数")
            }
        }
        Text(
            text = stringResource(AppR.string.audiobook_tts_custom_preset_label),
            style = MaterialTheme.typography.labelLarge
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            CustomPresetChip(cfg.preset == CustomHttpPreset.FISH_SPEECH, stringResource(AppR.string.audiobook_tts_preset_fish)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.FISH_SPEECH)))
            }
            CustomPresetChip(cfg.preset == CustomHttpPreset.GPT_SOVITS, stringResource(AppR.string.audiobook_tts_preset_sovits)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.GPT_SOVITS)))
            }
            CustomPresetChip(cfg.preset == CustomHttpPreset.SILICONFLOW_COSYVOICE, stringResource(AppR.string.audiobook_tts_preset_cosy)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.SILICONFLOW_COSYVOICE)))
            }
            CustomPresetChip(cfg.preset == CustomHttpPreset.OPENAI_COMPATIBLE, stringResource(AppR.string.audiobook_tts_custom_openai)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.OPENAI_COMPATIBLE)))
            }
            CustomPresetChip(cfg.preset == CustomHttpPreset.GENERIC_JSON_POST, stringResource(AppR.string.audiobook_tts_custom_post)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.GENERIC_JSON_POST)))
            }
            CustomPresetChip(cfg.preset == CustomHttpPreset.GENERIC_GET, stringResource(AppR.string.audiobook_tts_custom_get)) {
                onUpdate(settings.copy(customHttp = cfg.copy(preset = CustomHttpPreset.GENERIC_GET)))
            }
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
private fun CustomPresetChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImportReferenceAudioDialog(
    defaultConfig: moe.ouom.neriplayer.audiobook.schema.CustomHttpTtsConfig,
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        promptText: String,
        preset: CustomHttpPreset,
        endpointUrl: String,
        apiKey: String,
        model: String
    ) -> Unit
) {
    var name by remember { mutableStateOf("我的定制音色") }
    var promptText by remember { mutableStateOf("") }
    var preset by remember {
        mutableStateOf(
            if (defaultConfig.preset in setOf(
                    CustomHttpPreset.FISH_SPEECH,
                    CustomHttpPreset.GPT_SOVITS,
                    CustomHttpPreset.SILICONFLOW_COSYVOICE
                )
            ) defaultConfig.preset else CustomHttpPreset.FISH_SPEECH
        )
    }
    var endpointUrl by remember { mutableStateOf(defaultConfig.endpointUrl) }
    var apiKey by remember { mutableStateOf(defaultConfig.apiKey) }
    var model by remember { mutableStateOf(defaultConfig.model) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.audiobook_tts_import_ref_audio)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(AppR.string.audiobook_tts_voice_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    label = { Text(stringResource(AppR.string.audiobook_tts_voice_prompt_text_hint)) },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CustomPresetChip(preset == CustomHttpPreset.FISH_SPEECH, stringResource(AppR.string.audiobook_tts_preset_fish)) {
                        preset = CustomHttpPreset.FISH_SPEECH
                    }
                    CustomPresetChip(preset == CustomHttpPreset.GPT_SOVITS, stringResource(AppR.string.audiobook_tts_preset_sovits)) {
                        preset = CustomHttpPreset.GPT_SOVITS
                    }
                    CustomPresetChip(preset == CustomHttpPreset.SILICONFLOW_COSYVOICE, stringResource(AppR.string.audiobook_tts_preset_cosy)) {
                        preset = CustomHttpPreset.SILICONFLOW_COSYVOICE
                    }
                }
                OutlinedTextField(
                    value = endpointUrl,
                    onValueChange = { endpointUrl = it },
                    label = { Text(stringResource(AppR.string.audiobook_tts_custom_endpoint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(stringResource(AppR.string.audiobook_tts_custom_apikey)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, promptText, preset, endpointUrl, apiKey, model) }) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(AppR.string.audiobook_cancel))
            }
        }
    )
}
