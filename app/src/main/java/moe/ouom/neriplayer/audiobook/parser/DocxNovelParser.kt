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
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

internal object DocxNovelParser {
    private data class DocxParagraph(val text: String, val isHeading: Boolean)

    fun parse(inputStream: InputStream, fileName: String): ParsedNovelBook {
        val docXml = readDocumentXml(inputStream)
            ?: throw NovelImportException("DOCX 文件中未找到 word/document.xml")
        val paragraphs = parseParagraphs(docXml)
        val bookTitle = fileName.substringBeforeLast('.').ifBlank { "未命名文档" }
        val chapters = buildChapters(paragraphs, bookTitle)
        if (chapters.isEmpty()) {
            throw NovelImportException("DOCX 文件中未找到可读文本内容")
        }
        return ParsedNovelBook(
            title = bookTitle,
            author = "未知作者",
            format = NovelFormat.DOCX,
            chapters = chapters
        )
    }

    private fun readDocumentXml(inputStream: InputStream): String? {
        ZipInputStream(inputStream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                    return String(out.toByteArray(), StandardCharsets.UTF_8)
                }
                zip.closeEntry()
            }
        }
        return null
    }

    private fun parseParagraphs(xml: String): List<DocxParagraph> {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser().apply { setInput(StringReader(xml)) }
        val paragraphs = mutableListOf<DocxParagraph>()
        val currentText = StringBuilder()
        var isHeading = false
        var insideTextTag = false

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
                    "p" -> {
                        currentText.clear()
                        isHeading = false
                    }
                    "pStyle" -> {
                        val style = parser.getAttributeValue(null, "w:val")
                            ?: parser.getAttributeValue(null, "val")
                            ?: ""
                        if (style.startsWith("Heading", ignoreCase = true) || style.contains("标题")) {
                            isHeading = true
                        }
                    }
                    "t" -> insideTextTag = true
                    "br" -> currentText.append('\n')
                }
                XmlPullParser.TEXT -> if (insideTextTag) currentText.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name.substringAfter(':')) {
                    "t" -> insideTextTag = false
                    "p" -> {
                        val line = currentText.toString().trim()
                        if (line.isNotEmpty()) {
                            paragraphs += DocxParagraph(line, isHeading)
                        }
                    }
                }
            }
        }
        return paragraphs
    }

    private fun buildChapters(
        paragraphs: List<DocxParagraph>,
        fallbackTitle: String
    ): List<ParsedNovelChapter> {
        val hasExplicitHeadings = paragraphs.any { it.isHeading }
        if (!hasExplicitHeadings) {
            val joined = paragraphs.joinToString("\n") { it.text }
            return NovelTextCleaner.splitIntoChapters(joined, fallbackTitle)
        }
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

        for (p in paragraphs) {
            if (p.isHeading && p.text.length <= 60) {
                flush()
                currentTitle = p.text
            } else {
                buffer += p.text
            }
        }
        flush()
        return chapters
    }
}
