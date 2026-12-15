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
import java.io.File

@Serializable
enum class NovelFormat(
    val displayLabel: String,
    val extensions: List<String>
) {
    TXT("TXT", listOf("txt")),
    EPUB("EPUB", listOf("epub")),
    PDF("PDF", listOf("pdf")),
    DOCX("DOCX", listOf("docx")),
    MARKDOWN("Markdown", listOf("md", "markdown")),
    HTML("HTML", listOf("html", "htm"))
}

@Serializable
data class AudiobookChapterMeta(
    val index: Int,
    val title: String,
    val charCount: Int,
    val textFileName: String
)

@Serializable
data class AudiobookRecord(
    val id: String,
    val title: String,
    val author: String,
    val format: NovelFormat,
    val coverFilePath: String? = null,
    val sourceFileName: String,
    val importedAtMs: Long,
    val lastChapterIndex: Int = 0,
    val lastPositionMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
    val chapters: List<AudiobookChapterMeta>
)

data class SynthesizedAudioChapter(
    val audioFile: File,
    val mimeType: String,
    val durationMs: Long,
    val lrcText: String
)

data class AudiobookSynthesisStatus(
    val bookId: String,
    val chapterIndex: Int,
    val stageText: String,
    val progress: Float,
    val isSynthesizing: Boolean,
    val errorMessage: String? = null
)
