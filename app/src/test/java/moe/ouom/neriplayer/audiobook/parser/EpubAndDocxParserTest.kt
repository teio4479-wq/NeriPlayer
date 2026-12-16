package moe.ouom.neriplayer.audiobook.parser

import moe.ouom.neriplayer.audiobook.schema.NovelFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubAndDocxParserTest {

    @Test
    fun `parses epub metadata cover and spine chapters`() {
        val epubBytes = buildZipBytes(
            mapOf(
                "META-INF/container.xml" to """
                    <?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                      <rootfiles>
                        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                      </rootfiles>
                    </container>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                "OEBPS/content.opf" to """
                    <?xml version="1.0" encoding="utf-8"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                        <dc:title>星海漫游</dc:title>
                        <dc:creator>测试作者</dc:creator>
                        <meta name="cover" content="cover-img"/>
                      </metadata>
                      <manifest>
                        <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                        <item id="cover-img" href="images/cover.png" media-type="image/png"/>
                        <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                      </manifest>
                      <spine toc="ncx">
                        <itemref idref="ch1"/>
                      </spine>
                    </package>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                "OEBPS/toc.ncx" to """
                    <ncx><navMap><navPoint id="p1"><navLabel><text>第一卷 启航</text></navLabel><content src="text/ch1.xhtml"/></navPoint></navMap></ncx>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                "OEBPS/text/ch1.xhtml" to """
                    <html><body><p>飞船缓缓驶离近地轨道，窗外星光闪烁。</p><p>船长开启了超空间引擎。</p></body></html>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                "OEBPS/images/cover.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            )
        )

        val book = EpubNovelParser.parse(ByteArrayInputStream(epubBytes), "star.epub")
        assertEquals("星海漫游", book.title)
        assertEquals("测试作者", book.author)
        assertNotNull(book.coverBytes)
        assertEquals("png", book.coverExtension)
        assertEquals(1, book.chapters.size)
        assertEquals("第一卷 启航", book.chapters[0].title)
        assertTrue(book.chapters[0].content.contains("超空间引擎"))
    }

    @Test
    fun `parses docx headings and paragraphs`() {
        val docXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>第一章 山雨欲来</w:t></w:r></w:p>
                <w:p><w:r><w:t>乌云压低了屋檐，风声在院子里呼啸。</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>第二章 夜访</w:t></w:r></w:p>
                <w:p><w:r><w:t>三更时分，门外响起轻微的叩门声。</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val docxBytes = buildZipBytes(mapOf("word/document.xml" to docXml.toByteArray(StandardCharsets.UTF_8)))

        val book = DocxNovelParser.parse(ByteArrayInputStream(docxBytes), "rain.docx")
        assertEquals("rain", book.title)
        assertEquals(2, book.chapters.size)
        assertEquals("第一章 山雨欲来", book.chapters[0].title)
        assertEquals("第二章 夜访", book.chapters[1].title)
        assertTrue(book.chapters[1].content.contains("叩门声"))
    }

    @Test
    fun `sniffs novel formats without filename extension or generic mime type`() {
        val epubBytes = buildZipBytes(mapOf("META-INF/container.xml" to "<container/>".toByteArray()))
        val docxBytes = buildZipBytes(mapOf("word/document.xml" to "<document/>".toByteArray()))
        val pdfBytes = "%PDF-1.7\n...".toByteArray(StandardCharsets.US_ASCII)
        val htmlBytes = "<!DOCTYPE html><html><body><p>正文</p></body></html>".toByteArray(StandardCharsets.UTF_8)
        val gbTxtBytes = "第一章 初遇\n那年春天风很轻。".toByteArray(Charset.forName("GB18030"))

        assertEquals(
            NovelFormat.EPUB,
            NovelImportRouter.detectFormatFromNameMimeAndBytes("msf:1001", "application/octet-stream", epubBytes)
        )
        assertEquals(
            NovelFormat.DOCX,
            NovelImportRouter.detectFormatFromNameMimeAndBytes("msf:1002", "application/octet-stream", docxBytes)
        )
        assertEquals(
            NovelFormat.PDF,
            NovelImportRouter.detectFormatFromNameMimeAndBytes("msf:1003", "application/octet-stream", pdfBytes)
        )
        assertEquals(
            NovelFormat.HTML,
            NovelImportRouter.detectFormatFromNameMimeAndBytes("msf:1004", "application/octet-stream", htmlBytes)
        )
        assertEquals(
            NovelFormat.TXT,
            NovelImportRouter.detectFormatFromNameMimeAndBytes("msf:1005", "application/octet-stream", gbTxtBytes)
        )
        assertFalse(NovelTextCleaner.normalizeText("甲\u000C乙").contains('\u000C'))
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
