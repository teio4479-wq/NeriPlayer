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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.playback.AudiobookPlaybackLauncher
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCatalog
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCategory
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet as ModalBottomSheet

@Composable
internal fun AudiobookNowPlayingVoiceOverlay(
    visible: Boolean,
    fallbackSong: SongItem?
) {
    val activeSong by PlayerManager.currentSongFlow.collectAsStateWithLifecycle()
    val song = activeSong ?: fallbackSong
    val isAudiobook = song?.playlistContextId
        ?.startsWith(AudiobookPlaybackLauncher.AUDIOBOOK_CONTEXT_PREFIX) == true
    if (!visible || !isAudiobook) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = remember(context) { AudiobookPlaybackLauncher.getInstance(context) }
    val ttsSettings by launcher.ttsPrefs.settingsFlow.collectAsStateWithLifecycle()
    val importedProfiles by launcher.voiceLibrary.profilesFlow.collectAsStateWithLifecycle()
    val synthesisStatus by launcher.synthesisStatusFlow.collectAsStateWithLifecycle()

    var showQuickSheet by remember { mutableStateOf(false) }
    var showFullSettings by remember { mutableStateOf(false) }
    var isSwitching by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }

    val voiceLabel = remember(ttsSettings, importedProfiles, context) {
        resolveAudiobookVoiceLabel(context, ttsSettings, importedProfiles)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp, start = 64.dp, end = 108.dp)
                .clickable { showQuickSheet = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isSwitching || synthesisStatus?.isSynthesizing == true) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp)
                }
                Text(
                    text = if (isSwitching) {
                        stringResource(AppR.string.audiobook_nowplaying_switching_voice)
                    } else {
                        voiceLabel
                    },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showQuickSheet) {
        NowPlayingLiveVoiceSheet(
            currentSettings = ttsSettings,
            importedProfiles = importedProfiles,
            isSwitching = isSwitching,
            statusText = statusText,
            onDismiss = { showQuickSheet = false },
            onApplySettings = { nextSettings, label ->
                scope.launch {
                    isSwitching = true
                    statusText = context.getString(AppR.string.audiobook_nowplaying_switching_voice)
                    runCatching {
                        launcher.applySettingsAndReloadIfPlaying(nextSettings)
                    }.onSuccess {
                        statusText = context.getString(AppR.string.audiobook_nowplaying_voice_switch_done, label)
                    }.onFailure { err ->
                        statusText = context.getString(AppR.string.audiobook_synthesis_failed, err.message ?: "Error")
                    }
                    isSwitching = false
                }
            },
            onOpenFullSettings = {
                showQuickSheet = false
                showFullSettings = true
            }
        )
    }

    if (showFullSettings) {
        AudiobookTtsSettingsSheet(
            launcher = launcher,
            currentSettings = ttsSettings,
            onDismiss = { showFullSettings = false },
            onMessage = { statusText = it }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun NowPlayingLiveVoiceSheet(
    currentSettings: AudiobookTtsSettings,
    importedProfiles: List<ImportedVoiceProfile>,
    isSwitching: Boolean,
    statusText: String?,
    onDismiss: () -> Unit,
    onApplySettings: (AudiobookTtsSettings, String) -> Unit,
    onOpenFullSettings: () -> Unit
) {
    val context = LocalContext.current
    var draft by remember(currentSettings) { mutableStateOf(currentSettings) }
    var selectedCategory by remember { mutableStateOf(EdgeVoiceCategory.STORYTELLING) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(AppR.string.audiobook_nowplaying_voice_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onOpenFullSettings) {
                    Text(stringResource(AppR.string.audiobook_tts_custom_tab_title))
                }
            }

            if (isSwitching || !statusText.isNullOrBlank()) {
                LiveSwitchBanner(isSwitching = isSwitching, text = statusText.orEmpty())
            }

            if (importedProfiles.isNotEmpty()) {
                Text(
                    text = stringResource(AppR.string.audiobook_tts_imported_list_title, importedProfiles.size),
                    style = MaterialTheme.typography.labelLarge
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    importedProfiles.forEach { profile ->
                        val selected = draft.engine == TtsEngineKind.CUSTOM_HTTP &&
                            draft.selectedImportedVoiceId == profile.id
                        FilterChip(
                            selected = selected,
                            enabled = !isSwitching,
                            onClick = {
                                val updated = draft.copy(
                                    engine = TtsEngineKind.CUSTOM_HTTP,
                                    selectedImportedVoiceId = profile.id
                                )
                                draft = updated
                                onApplySettings(updated, profile.name)
                            },
                            label = { Text(profile.name) }
                        )
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EdgeVoiceCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat.label) }
                    )
                }
            }

            EdgeVoiceCatalog.presetsByCategory(selectedCategory).forEach { preset ->
                val isSelected = draft.engine == TtsEngineKind.EDGE_NEURAL &&
                    draft.edgePresetId == preset.presetId
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isSwitching) {
                            val updated = draft.copy(
                                engine = TtsEngineKind.EDGE_NEURAL,
                                edgePresetId = preset.presetId,
                                edgeVoiceId = preset.id
                            )
                            draft = updated
                            onApplySettings(updated, preset.displayName)
                        }
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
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
                }
            }

            HorizontalDivider()
            Text(
                text = stringResource(AppR.string.audiobook_tts_speech_rate, draft.speechRate),
                style = MaterialTheme.typography.bodyMedium
            )
            Slider(
                value = draft.speechRate,
                onValueChange = { draft = draft.copy(speechRate = it) },
                valueRange = 0.5f..2.0f
            )
            Text(
                text = stringResource(AppR.string.audiobook_tts_pitch, draft.pitch),
                style = MaterialTheme.typography.bodyMedium
            )
            Slider(
                value = draft.pitch,
                onValueChange = { draft = draft.copy(pitch = it) },
                valueRange = 0.5f..1.5f
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(AppR.string.audiobook_tts_breathing_pause_switch),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = draft.storytellingPauseEnabled,
                    onCheckedChange = { draft = draft.copy(storytellingPauseEnabled = it) }
                )
            }
            Button(
                enabled = !isSwitching,
                onClick = {
                    val label = resolveAudiobookVoiceLabel(context, draft, importedProfiles)
                    onApplySettings(draft, label)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(AppR.string.audiobook_nowplaying_apply_params))
            }
            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
private fun LiveSwitchBanner(isSwitching: Boolean, text: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isSwitching) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
            Text(text = text, style = MaterialTheme.typography.bodySmall)
        }
    }
}
