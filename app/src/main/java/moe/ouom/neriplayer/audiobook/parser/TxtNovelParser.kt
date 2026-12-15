package moe.ouom.neriplayer.audiobook.parser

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

import moe.ouom.neriplayer.audiobook.schema.NovelFormat

internal object TxtNovelParser {
    private val authorRegex = Regex("""^(?:作者|著|Author)[：:\s]+(.{1,40})$""", RegexOption.IGNORE_CASE)

    fun parse(bytes: ByteArray, fileName: String): ParsedNovelBook {
        val rawText = NovelTextCleaner.decodeBytesWithCharsetDetection(bytes)
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "未命名小说" }
        val chapters = NovelTextCleaner.splitIntoChapters(rawText, fallbackTitle)
        if (chapters.isEmpty()) {
            throw NovelImportException("TXT 文件中未找到可读文本内容")
        }
        val author = extractAuthorHint(rawText)
        return ParsedNovelBook(
            title = fallbackTitle,
            author = author,
            format = NovelFormat.TXT,
            chapters = chapters
        )
    }

    private fun extractAuthorHint(rawText: String): String {
        val previewLines = rawText.lineSequence().take(12)
        for (line in previewLines) {
            val match = authorRegex.matchEntire(line.trim())
            if (match != null) {
                return match.groupValues[1].trim()
            }
        }
        return "未知作者"
    }
}
