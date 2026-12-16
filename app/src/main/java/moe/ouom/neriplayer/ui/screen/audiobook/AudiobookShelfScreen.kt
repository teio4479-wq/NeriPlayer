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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.schema.AudiobookRecord
import moe.ouom.neriplayer.audiobook.schema.AudiobookSynthesisStatus
import java.io.File

@Composable
internal fun AudiobookShelfScreen(
    books: List<AudiobookRecord>,
    listState: LazyListState,
    isImporting: Boolean,
    scanProgressText: String?,
    synthesisStatus: AudiobookSynthesisStatus?,
    voiceSummary: String,
    onImportClick: () -> Unit,
    onScanFolderClick: () -> Unit,
    onVoiceSettingsClick: () -> Unit,
    onBookClick: (AudiobookRecord) -> Unit,
    onResumeBook: (AudiobookRecord) -> Unit,
    onDeleteBook: (AudiobookRecord) -> Unit
) {
    var pendingDeleteBook by remember { mutableStateOf<AudiobookRecord?>(null) }
    val recentBook = remember(books) {
        books.filter { it.lastPlayedAtMs > 0L }.maxByOrNull { it.lastPlayedAtMs }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header_actions") {
            AudiobookShelfActionRow(
                voiceSummary = voiceSummary,
                isImporting = isImporting,
                onImportClick = onImportClick,
                onScanFolderClick = onScanFolderClick,
                onVoiceSettingsClick = onVoiceSettingsClick
            )
        }

        if (isImporting) {
            item(key = "import_progress") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = scanProgressText?.takeIf { it.isNotBlank() }
                            ?: stringResource(AppR.string.audiobook_import_in_progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (synthesisStatus != null && synthesisStatus.isSynthesizing) {
            item(key = "shelf_synth_status") {
                SynthesisProgressCard(status = synthesisStatus)
            }
        }

        if (recentBook != null) {
            item(key = "continue_${recentBook.id}") {
                AudiobookContinueCard(
                    book = recentBook,
                    onClick = { onResumeBook(recentBook) }
                )
            }
        }

        if (books.isEmpty() && !isImporting) {
            item(key = "empty_state") {
                AudiobookEmptyStateCard(
                    onImportClick = onImportClick,
                    onScanFolderClick = onScanFolderClick
                )
            }
        } else {
            items(books, key = { it.id }) { book ->
                AudiobookItemCard(
                    book = book,
                    onClick = { onBookClick(book) },
                    onPlayClick = { onResumeBook(book) },
                    onDeleteClick = { pendingDeleteBook = book }
                )
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(84.dp))
        }
    }

    pendingDeleteBook?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteBook = null },
            title = { Text(stringResource(AppR.string.audiobook_delete_book_title)) },
            text = { Text(stringResource(AppR.string.audiobook_delete_book_message, target.title)) },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteBook(target)
                    pendingDeleteBook = null
                }) {
                    Text(stringResource(AppR.string.audiobook_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBook = null }) {
                    Text(stringResource(AppR.string.audiobook_cancel))
                }
            }
        )
    }
}

@Composable
private fun AudiobookShelfActionRow(
    voiceSummary: String,
    isImporting: Boolean,
    onImportClick: () -> Unit,
    onScanFolderClick: () -> Unit,
    onVoiceSettingsClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onImportClick,
                enabled = !isImporting,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(AppR.string.audiobook_import_action), maxLines = 1)
            }
            FilledTonalButton(
                onClick = onScanFolderClick,
                enabled = !isImporting,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(AppR.string.audiobook_scan_folder_action), maxLines = 1)
            }
        }
        OutlinedButton(
            onClick = onVoiceSettingsClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${stringResource(AppR.string.audiobook_voice_settings_action)} · $voiceSummary",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AudiobookContinueCard(
    book: AudiobookRecord,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AudiobookCoverThumbnail(book = book, sizeDp = 52)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(AppR.string.audiobook_continue_reading),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = book.chapters.getOrNull(book.lastChapterIndex)?.title
                        ?: stringResource(
                            AppR.string.audiobook_chapter_progress,
                            book.lastChapterIndex + 1,
                            book.chapters.size
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(onClick = onClick) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            }
        }
    }
}

@Composable
private fun AudiobookEmptyStateCard(
    onImportClick: () -> Unit,
    onScanFolderClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoStories,
                contentDescription = null,
                modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(AppR.string.audiobook_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(AppR.string.audiobook_empty_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onImportClick) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(AppR.string.audiobook_import_action))
                }
                OutlinedButton(onClick = onScanFolderClick) {
                    Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(AppR.string.audiobook_scan_folder_action))
                }
            }
        }
    }
}

@Composable
private fun AudiobookItemCard(
    book: AudiobookRecord,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AudiobookCoverThumbnail(book = book, sizeDp = 56)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${book.author} · ${book.format.displayLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(
                        AppR.string.audiobook_chapter_progress,
                        book.lastChapterIndex + 1,
                        book.chapters.size
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = onPlayClick) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            }
            IconButton(onClick = onDeleteClick) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
            }
        }
    }
}

@Composable
internal fun AudiobookCoverThumbnail(
    book: AudiobookRecord,
    sizeDp: Int
) {
    val coverFile = remember(book.coverFilePath) {
        book.coverFilePath?.let(::File)?.takeIf { it.exists() }
    }
    if (coverFile != null) {
        AsyncImage(
            model = coverFile,
            contentDescription = book.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Surface(
            modifier = Modifier.size(sizeDp.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = book.format.displayLabel.take(4),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}
