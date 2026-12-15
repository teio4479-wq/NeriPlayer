package moe.ouom.neriplayer.audiobook.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class NovelTextCleanerTest {

    @Test
    fun `detects utf8 and gbk encodings accurately`() {
        val sample = "第一章 初入江湖\n少年背着长剑走过青石街。"
        val utf8WithBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            sample.toByteArray(Charsets.UTF_8)
        assertEquals(sample, NovelTextCleaner.decodeBytesWithCharsetDetection(utf8WithBom))

        val gbkBytes = sample.toByteArray(Charset.forName("GBK"))
        assertEquals(sample, NovelTextCleaner.decodeBytesWithCharsetDetection(gbkBytes))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            sample.toByteArray(Charsets.UTF_16LE)
        assertEquals(sample, NovelTextCleaner.decodeBytesWithCharsetDetection(utf16Le))
    }

    @Test
    fun `splits chinese and english chapter headings cleanly`() {
        val novel = """
            楔子 缘起
            故事从这里开始。

            第一章 云起苍穹
            清晨的风吹过山谷。
            少年睁开双眼。

            Chapter 2 Awakening
            The journey begins at dawn.
        """.trimIndent()

        val chapters = NovelTextCleaner.splitIntoChapters(novel, "测试小说")
        assertEquals(3, chapters.size)
        assertEquals("楔子 缘起", chapters[0].title)
        assertEquals("第一章 云起苍穹", chapters[1].title)
        assertTrue(chapters[1].content.contains("少年睁开双眼"))
        assertEquals("Chapter 2 Awakening", chapters[2].title)
    }

    @Test
    fun `falls back to size based sections when no heading exists`() {
        val paragraph = "这是一段没有章节标题的正文内容，用于测试长文本自动分段功能。"
        val longText = (1..150).joinToString("\n") { paragraph }
        val chapters = NovelTextCleaner.splitIntoChapters(longText, "无章节散文")
        assertTrue(chapters.size >= 2)
        assertEquals("第 1 节", chapters[0].title)
    }

    @Test
    fun `decodes named and numeric html entities`() {
        val raw = "&ldquo;你好&rdquo;&amp;&#x4E16;&#30028;&hellip;"
        assertEquals("“你好”&世界…", NovelTextCleaner.decodeHtmlEntities(raw))
    }
}
