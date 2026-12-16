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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

object NovelImportRouter {
    private const val SNIFF_HEAD_BYTES = 16 * 1024

    fun parseFromUri(
        context: Context,
        uri: Uri,
        preferredDisplayName: String? = null
    ): ParsedNovelBook {
        val fileName = preferredDisplayName?.takeIf { it.isNotBlank() } ?: resolveDisplayName(context, uri)
        val mimeType = context.contentResolver.getType(uri).orEmpty()
        var format = detectFormat(fileName, mimeType)

        if (format == null) {
            val headBytes = readSampleBytes(context, uri)
            format = sniffFormatFromSample(headBytes)
            if (format == null && isZipSignature(headBytes)) {
                format = context.contentResolver.openInputStream(uri)?.use(::sniffZipOfficeOrEpubFormat)
            }
        }
        val resolvedFormat = format
            ?: throw NovelImportException(context.getString(AppR.string.audiobook_error_unsupported_format))

        val stream = context.contentResolver.openInputStream(uri)
            ?: throw NovelImportException("无法读取所选文件")
        stream.use { input ->
            return parseStream(context, input, fileName, resolvedFormat)
        }
    }

    internal fun detectFormat(fileName: String, mimeType: String): NovelFormat? {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        NovelFormat.entries.firstOrNull { ext in it.extensions }?.let { return it }
        return when (mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)) {
            "text/plain" -> NovelFormat.TXT
            "application/epub+zip" -> NovelFormat.EPUB
            "application/pdf" -> NovelFormat.PDF
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> NovelFormat.DOCX
            "text/markdown", "text/x-markdown" -> NovelFormat.MARKDOWN
            "text/html", "application/xhtml+xml" -> NovelFormat.HTML
            else -> null
        }
    }

    internal fun detectFormatFromNameMimeAndBytes(
        fileName: String,
        mimeType: String,
        sampleBytes: ByteArray
    ): NovelFormat? {
        detectFormat(fileName, mimeType)?.let { return it }
        sniffFormatFromSample(sampleBytes)?.let { return it }
        if (isZipSignature(sampleBytes)) {
            return ByteArrayInputStream(sampleBytes).use(::sniffZipOfficeOrEpubFormat)
        }
        return null
    }

    private fun readSampleBytes(context: Context, uri: Uri): ByteArray {
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(SNIFF_HEAD_BYTES)
            val out = ByteArrayOutputStream()
            var total = 0
            while (total < SNIFF_HEAD_BYTES) {
                val n = input.read(buf, 0, minOf(buf.size, SNIFF_HEAD_BYTES - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toByteArray()
        } ?: ByteArray(0)
    }

    internal fun isZipSignature(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())

    private fun sniffZipOfficeOrEpubFormat(stream: InputStream): NovelFormat? {
        return runCatching {
            ZipInputStream(stream).use { zip ->
                var hasEpubHint = false
                var hasDocxHint = false
                var scanned = 0
                while (scanned < 64) {
                    val entry = zip.nextEntry ?: break
                    val lower = entry.name.trimStart('/').lowercase(Locale.ROOT)
                    if (lower == "word/document.xml" || lower.startsWith("word/")) {
                        hasDocxHint = true
                        break
                    }
                    if (lower == "meta-inf/container.xml" || lower.endsWith(".opf") || lower == "mimetype") {
                        hasEpubHint = true
                    }
                    zip.closeEntry()
                    scanned++
                }
                when {
                    hasDocxHint -> NovelFormat.DOCX
                    hasEpubHint -> NovelFormat.EPUB
                    else -> null
                }
            }
        }.getOrNull()
    }

    internal fun sniffFormatFromSample(bytes: ByteArray): NovelFormat? {
        if (bytes.isEmpty()) return null
        if (bytes.size >= 5 && String(bytes, 0, 5, StandardCharsets.US_ASCII) == "%PDF-") {
            return NovelFormat.PDF
        }
        if (isZipSignature(bytes)) {
            return null
        }
        if (!isLikelyReadableText(bytes)) return null
        val preview = NovelTextCleaner.decodeBytesWithCharsetDetection(bytes)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .take(512)
            .lowercase(Locale.ROOT)
        if (preview.startsWith("<!doctype html") || preview.startsWith("<html") || preview.contains("<body")) {
            return NovelFormat.HTML
        }
        return if (preview.any { !it.isWhitespace() }) NovelFormat.TXT else null
    }

    private fun isLikelyReadableText(bytes: ByteArray): Boolean {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) return true
        }
        val limit = minOf(bytes.size, 4096)
        var nulCount = 0
        for (i in 0 until limit) {
            if (bytes[i] == 0.toByte()) nulCount++
        }
        return nulCount * 100 < limit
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
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "novel"
    }
}
