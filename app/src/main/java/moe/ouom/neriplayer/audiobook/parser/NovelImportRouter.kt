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

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.schema.NovelFormat
import java.io.InputStream

object NovelImportRouter {
    fun parseFromUri(context: Context, uri: Uri): ParsedNovelBook {
        val fileName = resolveDisplayName(context, uri)
        val mimeType = context.contentResolver.getType(uri).orEmpty()
        val format = detectFormat(fileName, mimeType)
            ?: throw NovelImportException(context.getString(AppR.string.audiobook_error_unsupported_format))

        val stream = context.contentResolver.openInputStream(uri)
            ?: throw NovelImportException("无法读取所选文件")
        stream.use { input ->
            return parseStream(context, input, fileName, format)
        }
    }

    internal fun detectFormat(fileName: String, mimeType: String): NovelFormat? {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        NovelFormat.entries.firstOrNull { ext in it.extensions }?.let { return it }
        return when (mimeType.lowercase()) {
            "text/plain" -> NovelFormat.TXT
            "application/epub+zip" -> NovelFormat.EPUB
            "application/pdf" -> NovelFormat.PDF
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> NovelFormat.DOCX
            "text/markdown", "text/x-markdown" -> NovelFormat.MARKDOWN
            "text/html", "application/xhtml+xml" -> NovelFormat.HTML
            else -> null
        }
    }

    private fun parseStream(
        context: Context,
        input: InputStream,
        fileName: String,
        format: NovelFormat
    ): ParsedNovelBook {
        val book = when (format) {
            NovelFormat.TXT -> TxtNovelParser.parse(input.readBytes(), fileName)
            NovelFormat.EPUB -> EpubNovelParser.parse(input, fileName)
            NovelFormat.PDF -> PdfNovelParser.parse(context, input, fileName)
            NovelFormat.DOCX -> DocxNovelParser.parse(input, fileName)
            NovelFormat.MARKDOWN -> MarkupNovelParser.parseMarkdown(input.readBytes(), fileName)
            NovelFormat.HTML -> MarkupNovelParser.parseHtml(input.readBytes(), fileName)
        }
        if (book.chapters.isEmpty()) {
            throw NovelImportException(context.getString(AppR.string.audiobook_error_empty_book))
        }
        return book
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "novel.txt"
    }
}
