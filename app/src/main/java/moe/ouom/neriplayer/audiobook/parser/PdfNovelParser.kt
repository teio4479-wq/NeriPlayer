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
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.audiobook.schema.NovelFormat
import java.io.InputStream

internal object PdfNovelParser {
    @Volatile
    private var pdfBoxInitialized = false

    fun parse(context: Context, inputStream: InputStream, fileName: String): ParsedNovelBook {
        if (!pdfBoxInitialized) {
            PDFBoxResourceLoader.init(context.applicationContext)
            pdfBoxInitialized = true
        }
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "未命名 PDF" }
        PDDocument.load(inputStream).use { document ->
            val info = document.documentInformation
            val title = info?.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackTitle
            val author = info?.author?.trim()?.takeIf { it.isNotEmpty() } ?: "未知作者"
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            val extractedText = stripper.getText(document)
            val chapters = NovelTextCleaner.splitIntoChapters(extractedText, title)
            if (chapters.isEmpty()) {
                throw NovelImportException(context.getString(AppR.string.audiobook_error_scanned_pdf))
            }
            return ParsedNovelBook(
                title = title,
                author = author,
                format = NovelFormat.PDF,
                chapters = chapters
            )
        }
    }
}
