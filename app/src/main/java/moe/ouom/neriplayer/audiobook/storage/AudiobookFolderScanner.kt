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
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.audiobook.schema.AudiobookRecord
import moe.ouom.neriplayer.audiobook.schema.NovelFormat
import moe.ouom.neriplayer.common.logging.NPLogger
import java.util.Locale

data class AudiobookFolderScanSummary(
    val scannedFiles: Int,
    val importedBooks: List<AudiobookRecord>,
    val skippedExisting: Int,
    val failedFiles: Int
)

internal class AudiobookFolderScanner(
    private val context: Context,
    private val repository: AudiobookRepository
) {
    private val supportedExtensions = NovelFormat.entries.flatMapTo(hashSetOf()) { it.extensions }

    suspend fun scanFolderAndImport(
        treeUri: Uri,
        onProgress: (processed: Int, total: Int, currentName: String) -> Unit
    ): AudiobookFolderScanSummary = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalArgumentException("无法读取所选文件夹")
        val candidates = mutableListOf<DocumentFile>()
        collectSupportedFiles(root, depth = 0, out = candidates)

        val existingNames = repository.booksFlow.value
            .mapNotNull { it.sourceFileName.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT) }
            .toMutableSet()

        val imported = mutableListOf<AudiobookRecord>()
        var skipped = 0
        var failed = 0

        candidates.forEachIndexed { index, doc ->
            coroutineContext.ensureActive()
            val fileName = doc.name.orEmpty()
            onProgress(index + 1, candidates.size, fileName)
            val normalizedName = fileName.lowercase(Locale.ROOT)
            if (normalizedName.isNotBlank() && normalizedName in existingNames) {
                skipped++
                return@forEachIndexed
            }
            runCatching {
                repository.importFromUri(doc.uri, preferredDisplayName = fileName)
            }.onSuccess { record ->
                imported += record
                if (normalizedName.isNotBlank()) existingNames += normalizedName
            }.onFailure { err ->
                failed++
                NPLogger.w("NERI-AudiobookScan", "Skip unreadable novel $fileName: ${err.message}")
            }
        }

        AudiobookFolderScanSummary(
            scannedFiles = candidates.size,
            importedBooks = imported,
            skippedExisting = skipped,
            failedFiles = failed
        )
    }

    private fun collectSupportedFiles(
        dir: DocumentFile,
        depth: Int,
        out: MutableList<DocumentFile>
    ) {
        if (depth > MAX_SCAN_DEPTH || !dir.isDirectory) return
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            val name = child.name.orEmpty()
            if (name.startsWith('.')) continue
            if (child.isDirectory) {
                if (!name.equals("Android", ignoreCase = true)) {
                    collectSupportedFiles(child, depth + 1, out)
                }
            } else if (child.isFile && isSupportedNovelDocument(name, child.length())) {
                out += child
            }
        }
    }

    private fun isSupportedNovelDocument(fileName: String, byteLength: Long): Boolean {
        if (byteLength in 1L..63L) return false
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in supportedExtensions
    }

    companion object {
        private const val MAX_SCAN_DEPTH = 5
    }
}
