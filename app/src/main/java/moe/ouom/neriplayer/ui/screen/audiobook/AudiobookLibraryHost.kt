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

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.playback.AudiobookPlaybackLauncher
import moe.ouom.neriplayer.audiobook.schema.AudiobookRecord
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCatalog
import moe.ouom.neriplayer.audiobook.schema.ImportedVoiceProfile
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.ui.feedback.NeriSnackbarHost
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

@Composable
fun AudiobookLibraryHost(
    onListStateAvailable: (LazyListState) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = remember(context) { AudiobookPlaybackLauncher.getInstance(context) }
    val books by launcher.repository.booksFlow.collectAsStateWithLifecycle()
    val ttsSettings by launcher.ttsPrefs.settingsFlow.collectAsStateWithLifecycle()
    val importedProfiles by launcher.voiceLibrary.profilesFlow.collectAsStateWithLifecycle()
    val synthesisStatus by launcher.synthesisStatusFlow.collectAsStateWithLifecycle()

    val shelfListState = rememberLazyListState()
    val detailListState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var isImporting by remember { mutableStateOf(false) }
    var scanProgressText by remember { mutableStateOf<String?>(null) }
    var showTtsSettings by remember { mutableStateOf(false) }

    val selectedBook: AudiobookRecord? = remember(books, selectedBookId) {
        selectedBookId?.let { id -> books.firstOrNull { it.id == id } }
    }

    LaunchedEffect(selectedBook, shelfListState, detailListState) {
        onListStateAvailable(if (selectedBook == null) shelfListState else detailListState)
    }

    BackHandler(enabled = selectedBook != null) {
        selectedBookId = null
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            scanProgressText = null
            try {
                var lastImported: AudiobookRecord? = null
                uris.forEach { uri ->
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    lastImported = launcher.repository.importFromUri(uri)
                }
                lastImported?.let { book ->
                    selectedBookId = book.id
                    snackbarHostState.showNeriSnackbar(
                        context.getString(AppR.string.audiobook_import_success, book.title, book.chapters.size)
                    )
                }
            } catch (e: Exception) {
                snackbarHostState.showNeriSnackbar(
                    context.getString(AppR.string.audiobook_import_failed, e.message ?: "Unknown")
                )
            } finally {
                isImporting = false
            }
        }
    }

    val scanFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            scanProgressText = context.getString(AppR.string.audiobook_import_in_progress)
            try {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val summary = launcher.scanFolderAndImport(treeUri) { done, total, name ->
                    scanProgressText = context.getString(AppR.string.audiobook_scan_in_progress, done, total, name)
                }
                val msg = if (summary.scannedFiles == 0) {
                    context.getString(AppR.string.audiobook_scan_empty)
                } else {
                    context.getString(
                        AppR.string.audiobook_scan_summary,
                        summary.importedBooks.size,
                        summary.skippedExisting,
                        summary.failedFiles
                    )
                }
                snackbarHostState.showNeriSnackbar(msg)
            } catch (e: Exception) {
                snackbarHostState.showNeriSnackbar(
                    context.getString(AppR.string.audiobook_import_failed, e.message ?: "Unknown")
                )
            } finally {
                scanProgressText = null
                isImporting = false
            }
        }
    }

    val currentVoiceSummary = remember(ttsSettings, importedProfiles, context) {
        resolveAudiobookVoiceLabel(context, ttsSettings, importedProfiles)
    }

    fun launchPlayback(bookId: String, chapterIndex: Int, resumePosMs: Long = 0L) {
        scope.launch {
            runCatching {
                launcher.playChapter(bookId, chapterIndex, resumePosMs)
            }.onFailure { error ->
                snackbarHostState.showNeriSnackbar(
                    context.getString(AppR.string.audiobook_synthesis_failed, error.message ?: "Error")
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (selectedBook == null) {
            AudiobookShelfScreen(
                books = books,
                listState = shelfListState,
                isImporting = isImporting,
                scanProgressText = scanProgressText,
                synthesisStatus = synthesisStatus,
                voiceSummary = currentVoiceSummary,
                onImportClick = { importLauncher.launch(arrayOf("*/*")) },
                onScanFolderClick = { scanFolderLauncher.launch(null) },
                onVoiceSettingsClick = { showTtsSettings = true },
                onBookClick = { book -> selectedBookId = book.id },
                onResumeBook = { book -> launchPlayback(book.id, book.lastChapterIndex, book.lastPositionMs) },
                onDeleteBook = { book -> scope.launch { launcher.repository.deleteBook(book.id) } }
            )
        } else {
            AudiobookDetailScreen(
                book = selectedBook,
                listState = detailListState,
                repository = launcher.repository,
                ttsSettings = ttsSettings,
                voiceSummary = currentVoiceSummary,
                synthesisStatus = synthesisStatus,
                onBack = { selectedBookId = null },
                onVoiceSettingsClick = { showTtsSettings = true },
                onChapterClick = { chapterIndex ->
                    val resumeMs = if (chapterIndex == selectedBook.lastChapterIndex) {
                        selectedBook.lastPositionMs
                    } else 0L
                    launchPlayback(selectedBook.id, chapterIndex, resumeMs)
                }
            )
        }

        NeriSnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
        )
    }

    if (showTtsSettings) {
        AudiobookTtsSettingsSheet(
            launcher = launcher,
            currentSettings = ttsSettings,
            onDismiss = { showTtsSettings = false },
            onMessage = { msg -> scope.launch { snackbarHostState.showNeriSnackbar(msg) } }
        )
    }
}

internal fun resolveAudiobookVoiceLabel(
    context: android.content.Context,
    settings: AudiobookTtsSettings,
    importedProfiles: List<ImportedVoiceProfile> = emptyList()
): String = when (settings.engine) {
    TtsEngineKind.EDGE_NEURAL -> EdgeVoiceCatalog.findByPresetOrVoiceId(
        settings.edgePresetId,
        settings.edgeVoiceId
    ).displayName
    TtsEngineKind.GOOGLE_FREE -> context.getString(AppR.string.audiobook_tts_engine_google)
    TtsEngineKind.SYSTEM_ANDROID -> settings.systemVoiceName.ifBlank {
        context.getString(AppR.string.audiobook_tts_engine_system)
    }
    TtsEngineKind.CUSTOM_HTTP -> {
        val profile = importedProfiles.firstOrNull { it.id == settings.selectedImportedVoiceId }
        profile?.name?.takeIf { it.isNotBlank() }
            ?: settings.customHttp.voice.ifBlank {
                context.getString(AppR.string.audiobook_tts_engine_custom)
            }
    }
}
