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

internal object MarkupNovelParser {
    private val scriptOrStyleRegex = Regex("""<(script|style|head)\b[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val blockBreakRegex = Regex("""</?(?:p|div|br|h[1-6]|li|tr|blockquote|section|article)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val htmlTitleRegex = Regex("""<title\b[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
    private val mdHeadingRegex = Regex("""^#{1,3}\s+(.+)$""")
    private val mdLinkRegex = Regex("""\[([^\]]+)\]\([^)]+\)""")
    private val mdInlineSyntaxRegex = Regex("""[*_`~>]+""")

    fun parseMarkdown(bytes: ByteArray, fileName: String): ParsedNovelBook {
        val text = NovelTextCleaner.decodeBytesWithCharsetDetection(bytes)
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "未命名笔记" }
        val chapters = splitMarkdownChapters(text, fallbackTitle)
        if (chapters.isEmpty()) {
            throw NovelImportException("Markdown 文件中未找到可读内容")
        }
        return ParsedNovelBook(
            title = fallbackTitle,
            author = "未知作者",
            format = NovelFormat.MARKDOWN,
            chapters = chapters
        )
    }

    fun parseHtml(bytes: ByteArray, fileName: String): ParsedNovelBook {
        val html = NovelTextCleaner.decodeBytesWithCharsetDetection(bytes)
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { "未命名网页" }
        val extractedTitle = extractHtmlTitle(html)?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val plain = extractPlainTextFromHtml(html)
        val chapters = NovelTextCleaner.splitIntoChapters(plain, extractedTitle)
        if (chapters.isEmpty()) {
            throw NovelImportException("HTML 文件中未找到可读正文")
        }
        return ParsedNovelBook(
            title = extractedTitle,
            author = "未知作者",
            format = NovelFormat.HTML,
            chapters = chapters
        )
    }

    fun extractHtmlTitle(html: String): String? =
        htmlTitleRegex.find(html)?.groupValues?.getOrNull(1)
            ?.let(NovelTextCleaner::decodeHtmlEntities)
            ?.trim()

    fun extractPlainTextFromHtml(html: String): String {
        val withoutScripts = scriptOrStyleRegex.replace(html, "\n")
        val withLineBreaks = blockBreakRegex.replace(withoutScripts, "\n")
        val noTags = htmlTagRegex.replace(withLineBreaks, "")
        val decoded = NovelTextCleaner.decodeHtmlEntities(noTags)
        return NovelTextCleaner.normalizeText(decoded)
    }

    private fun splitMarkdownChapters(raw: String, fallbackTitle: String): List<ParsedNovelChapter> {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val chapters = mutableListOf<ParsedNovelChapter>()
        var currentTitle: String? = null
        val buffer = mutableListOf<String>()

        fun flush() {
            val content = buffer.joinToString("\n").trim()
            if (content.isNotEmpty()) {
                chapters += ParsedNovelChapter(currentTitle ?: fallbackTitle, content)
            }
            buffer.clear()
        }

        for (line in lines) {
            val trimmed = line.trim()
            val headingMatch = mdHeadingRegex.matchEntire(trimmed)
            if (headingMatch != null) {
                flush()
                currentTitle = cleanMarkdownLine(headingMatch.groupValues[1])
            } else {
                val cleaned = cleanMarkdownLine(trimmed)
                if (cleaned.isNotEmpty()) buffer += cleaned
            }
        }
        flush()
        return if (chapters.size <= 1) {
            val fullText = chapters.firstOrNull()?.content ?: NovelTextCleaner.normalizeText(raw)
            NovelTextCleaner.splitIntoChapters(fullText, fallbackTitle)
        } else {
            chapters
        }
    }

    private fun cleanMarkdownLine(line: String): String {
        val unlinked = mdLinkRegex.replace(line) { it.groupValues[1] }
        return mdInlineSyntaxRegex.replace(unlinked, "").trim()
    }
}
