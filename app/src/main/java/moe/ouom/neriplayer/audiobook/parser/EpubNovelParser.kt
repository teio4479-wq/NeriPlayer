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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

internal object EpubNovelParser {
    private const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 80 * 1024 * 1024

    private data class OpfPackage(
        val title: String,
        val author: String,
        val coverHref: String?,
        val manifestHrefs: Map<String, String>,
        val spineIds: List<String>,
        val ncxHref: String?
    )

    fun parse(inputStream: InputStream, fileName: String): ParsedNovelBook {
        val entries = readZipEntries(inputStream)
        val opfPath = findOpfPath(entries)
            ?: throw NovelImportException("EPUB 缺少 container.xml 或 OPF 索引")
        val opfBytes = entries[opfPath]
            ?: throw NovelImportException("EPUB 缺少内容清单文件: $opfPath")
        val opf = parseOpfPackage(String(opfBytes, StandardCharsets.UTF_8))
        val opfDir = opfPath.substringBeforeLast('/', "")
        val tocTitles = loadTocTitles(entries, opfDir, opf.ncxHref)
        val chapters = extractChapters(entries, opfDir, opf, tocTitles)
        if (chapters.isEmpty()) {
            throw NovelImportException("未能从 EPUB 中提取到可读章节")
        }
        val coverPair = extractCover(entries, opfDir, opf.coverHref)
        return ParsedNovelBook(
            title = opf.title.ifBlank { fileName.substringBeforeLast('.') },
            author = opf.author.ifBlank { "未知作者" },
            format = NovelFormat.EPUB,
            coverBytes = coverPair?.first,
            coverExtension = coverPair?.second,
            chapters = chapters
        )
    }

    private fun readZipEntries(inputStream: InputStream): Map<String, ByteArray> {
        val entries = linkedMapOf<String, ByteArray>()
        var totalBytes = 0L
        ZipInputStream(inputStream).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory) {
                    val data = readSingleZipEntry(zip)
                    totalBytes += data.size
                    if (totalBytes > MAX_TOTAL_BYTES) {
                        throw NovelImportException("EPUB 解压体积过大，已终止导入")
                    }
                    entries[entry.name.trimStart('/')] = data
                }
                zip.closeEntry()
            }
        }
        return entries
    }

    private fun readSingleZipEntry(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var written = 0
        while (true) {
            val read = zip.read(buffer)
            if (read <= 0) break
            written += read
            if (written > MAX_ENTRY_BYTES) {
                throw NovelImportException("EPUB 单个资源体积过大")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun findOpfPath(entries: Map<String, ByteArray>): String? {
        val container = entries["META-INF/container.xml"] ?: return entries.keys.firstOrNull { it.endsWith(".opf") }
        val parser = newXmlParser(String(container, StandardCharsets.UTF_8))
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG && parser.name.equals("rootfile", ignoreCase = true)) {
                val path = parser.getAttributeValue(null, "full-path")
                if (!path.isNullOrBlank()) return path.trimStart('/')
            }
        }
        return entries.keys.firstOrNull { it.endsWith(".opf") }
    }

    private fun parseOpfPackage(xml: String): OpfPackage {
        val parser = newXmlParser(xml)
        var title = ""
        var author = ""
        var coverId: String? = null
        var coverHrefFromProperty: String? = null
        var ncxId: String? = null
        val manifest = linkedMapOf<String, String>()
        val spine = mutableListOf<String>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            val localName = parser.name.substringAfter(':').lowercase()
            when (localName) {
                "title" -> if (title.isBlank()) title = parser.nextText().trim()
                "creator" -> if (author.isBlank()) author = parser.nextText().trim()
                "meta" -> if (parser.getAttributeValue(null, "name") == "cover") {
                    coverId = parser.getAttributeValue(null, "content")
                }
                "item" -> {
                    val id = parser.getAttributeValue(null, "id").orEmpty()
                    val href = parser.getAttributeValue(null, "href").orEmpty()
                    val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                    val props = parser.getAttributeValue(null, "properties").orEmpty()
                    if (id.isNotBlank() && href.isNotBlank()) manifest[id] = href
                    if ("cover-image" in props.split(' ') && href.isNotBlank()) coverHrefFromProperty = href
                    if (mediaType == "application/x-dtbncx+xml") ncxId = id
                }
                "itemref" -> {
                    val idRef = parser.getAttributeValue(null, "idref")
                    if (!idRef.isNullOrBlank()) spine += idRef
                }
                "spine" -> if (ncxId == null) ncxId = parser.getAttributeValue(null, "toc")
            }
        }
        val coverHref = coverHrefFromProperty ?: coverId?.let { manifest[it] }
        return OpfPackage(title, author, coverHref, manifest, spine, ncxId?.let { manifest[it] })
    }

    private fun loadTocTitles(
        entries: Map<String, ByteArray>,
        opfDir: String,
        ncxHref: String?
    ): Map<String, String> {
        val resolvedPath = resolveRelativePath(opfDir, ncxHref ?: return emptyMap())
        val ncxBytes = entries[resolvedPath] ?: return emptyMap()
        val ncxDir = resolvedPath.substringBeforeLast('/', "")
        val titles = linkedMapOf<String, String>()
        val parser = newXmlParser(String(ncxBytes, StandardCharsets.UTF_8))
        var pendingLabel = ""
        var inLabelText = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.substringAfter(':').lowercase()
                    if (tag == "text") inLabelText = true
                    if (tag == "content") {
                        val src = parser.getAttributeValue(null, "src")?.substringBefore('#')
                        if (!src.isNullOrBlank() && pendingLabel.isNotBlank()) {
                            titles.putIfAbsent(resolveRelativePath(ncxDir, src), pendingLabel)
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inLabelText) pendingLabel = parser.text.trim()
                XmlPullParser.END_TAG -> if (parser.name.substringAfter(':').lowercase() == "text") inLabelText = false
            }
        }
        return titles
    }

    private fun extractChapters(
        entries: Map<String, ByteArray>,
        opfDir: String,
        opf: OpfPackage,
        tocTitles: Map<String, String>
    ): List<ParsedNovelChapter> {
        val chapters = mutableListOf<ParsedNovelChapter>()
        for (idRef in opf.spineIds) {
            val href = opf.manifestHrefs[idRef] ?: continue
            val fullPath = resolveRelativePath(opfDir, href)
            val htmlBytes = entries[fullPath] ?: continue
            val html = NovelTextCleaner.decodeBytesWithCharsetDetection(htmlBytes)
            val bodyText = MarkupNovelParser.extractPlainTextFromHtml(html)
            if (bodyText.length < 15) continue
            val fallbackTitle = MarkupNovelParser.extractHtmlTitle(html)
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
                ?: bodyText.lineSequence().firstOrNull()?.take(28)
                ?: "第 ${chapters.size + 1} 章"
            val title = tocTitles[fullPath] ?: fallbackTitle
            chapters += ParsedNovelChapter(title = title, content = bodyText)
        }
        return chapters
    }

    private fun extractCover(
        entries: Map<String, ByteArray>,
        opfDir: String,
        coverHref: String?
    ): Pair<ByteArray, String>? {
        if (coverHref.isNullOrBlank()) return null
        val path = resolveRelativePath(opfDir, coverHref)
        val bytes = entries[path] ?: return null
        val ext = path.substringAfterLast('.', "jpg").lowercase()
        return bytes to ext
    }

    private fun resolveRelativePath(baseDir: String, href: String): String {
        val cleanHref = href.substringBefore('#').trimStart('/')
        val combined = if (baseDir.isBlank()) cleanHref else "$baseDir/$cleanHref"
        return runCatching {
            URI(combined).normalize().path.trimStart('/')
        }.getOrDefault(combined)
    }

    private fun newXmlParser(content: String): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        return factory.newPullParser().apply { setInput(StringReader(content)) }
    }
}
