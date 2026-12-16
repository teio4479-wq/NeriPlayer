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

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal object NovelTextCleaner {
    private const val FALLBACK_SECTION_TARGET_CHARS = 3500

    private val chapterHeadingRegex = Regex(
        """^(?:第\s*[零一二三四五六七八九十百千万两〇0-9]{1,9}\s*[章节回卷部集篇](?:[\s：:、.—\-].*)?|""" +
            """(?:序章|序言|楔子|引子|前言|尾声|终章|后记|番外(?:\s*[一二三四五六七八九十0-9]*)?)(?:[\s：:].*)?|""" +
            """Chapter\s+[0-9IVXLCDM]+(?:[\s:.\-].*)?|Prologue(?:[\s:.\-].*)?|Epilogue(?:[\s:.\-].*)?)$""",
        RegexOption.IGNORE_CASE
    )

    private val numericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")

    private val namedEntities = mapOf(
        "&nbsp;" to " ",
        "&amp;" to "&",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&apos;" to "'",
        "&#39;" to "'",
        "&ldquo;" to "“",
        "&rdquo;" to "”",
        "&lsquo;" to "‘",
        "&rsquo;" to "’",
        "&mdash;" to "—",
        "&hellip;" to "…"
    )

    fun decodeBytesWithCharsetDetection(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        detectBomText(bytes)?.let { return it }
        if (isValidUtf8(bytes)) {
            return String(bytes, StandardCharsets.UTF_8)
        }
        val gb18030 = runCatching { Charset.forName("GB18030") }.getOrDefault(StandardCharsets.ISO_8859_1)
        return String(bytes, gb18030)
    }

    private fun detectBomText(bytes: ByteArray): String? = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
            String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        else -> null
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        }.getOrDefault(false)
    }

    fun normalizeText(raw: String): String {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                val code = ch.code
                val invalidCtrl = (code in 0x00..0x08) || code == 0x0B || code == 0x0C || (code in 0x0E..0x1F)
                if (!invalidCtrl) append(ch)
            }
        }
        val unified = cleaned
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        return unified.lineSequence()
            .map { line -> line.trim().trim('\u3000') }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun splitParagraphs(text: String): List<String> =
        normalizeText(text)
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun decodeHtmlEntities(text: String): String {
        var result = text
        for ((entity, replacement) in namedEntities) {
            if (result.contains(entity)) {
                result = result.replace(entity, replacement)
            }
        }
        return numericEntityRegex.replace(result) { match ->
            val token = match.groupValues[1]
            val codePoint = if (token.startsWith("x", ignoreCase = true)) {
                token.drop(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
    }

    private data class HeadingSplitResult(
        val chapters: List<ParsedNovelChapter>,
        val matchedExplicitHeading: Boolean
    )

    fun splitIntoChapters(rawText: String, fallbackBookTitle: String): List<ParsedNovelChapter> {
        val lines = splitParagraphs(rawText)
        if (lines.isEmpty()) return emptyList()
        val headingResult = collectHeadingChapters(lines)
        if (headingResult.matchedExplicitHeading && headingResult.chapters.isNotEmpty()) {
            return headingResult.chapters
        }
        return splitByParagraphSize(lines, fallbackBookTitle)
    }

    private fun collectHeadingChapters(lines: List<String>): HeadingSplitResult {
        val result = mutableListOf<ParsedNovelChapter>()
        var currentTitle: String? = null
        var matchedExplicitHeading = false
        val buffer = mutableListOf<String>()

        fun flushChapter() {
            val content = buffer.joinToString("\n").trim()
            if (content.isNotEmpty()) {
                result += ParsedNovelChapter(
                    title = currentTitle ?: "前言",
                    content = content
                )
            }
            buffer.clear()
        }

        for (line in lines) {
            if (line.length <= 60 && chapterHeadingRegex.matches(line)) {
                flushChapter()
                currentTitle = line
                matchedExplicitHeading = true
            } else {
                buffer += line
            }
        }
        flushChapter()
        return HeadingSplitResult(result, matchedExplicitHeading)
    }

    private fun splitByParagraphSize(
        lines: List<String>,
        fallbackBookTitle: String
    ): List<ParsedNovelChapter> {
        val sections = mutableListOf<ParsedNovelChapter>()
        val buffer = mutableListOf<String>()
        var charCount = 0
        for (line in lines) {
            buffer += line
            charCount += line.length
            if (charCount >= FALLBACK_SECTION_TARGET_CHARS) {
                sections += ParsedNovelChapter(
                    title = "第 ${sections.size + 1} 节",
                    content = buffer.joinToString("\n")
                )
                buffer.clear()
                charCount = 0
            }
        }
        if (buffer.isNotEmpty()) {
            val title = if (sections.isEmpty()) fallbackBookTitle.ifBlank { "正文" } else "第 ${sections.size + 1} 节"
            sections += ParsedNovelChapter(title = title, content = buffer.joinToString("\n"))
        }
        return sections
    }
}
