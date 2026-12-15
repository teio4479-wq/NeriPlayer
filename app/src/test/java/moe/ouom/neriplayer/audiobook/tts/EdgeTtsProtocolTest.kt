package moe.ouom.neriplayer.audiobook.tts

import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class EdgeTtsProtocolTest {

    @Test
    fun `generates deterministic uppercase 64-char hex Sec-MS-GEC token`() {
        val t1 = EdgeTtsProtocol.generateSecMsGecToken(1_700_000_010_000L)
        val t2 = EdgeTtsProtocol.generateSecMsGecToken(1_700_000_090_000L)
        assertEquals(64, t1.length)
        assertTrue(t1.all { it in '0'..'9' || it in 'A'..'F' })
        // Within the same 5-minute window, token should remain identical
        assertEquals(t1, t2)
    }

    @Test
    fun `escapes xml special characters inside ssml payload`() {
        val ssml = EdgeTtsProtocol.buildSsmlMessage(
            requestId = "req1",
            voiceId = "zh-CN-YunxiNeural",
            rate = 1.2f,
            pitch = 0.9f,
            text = "A & B < C > \"D\" 'E'",
            nowMillis = 1_700_000_000_000L
        )
        assertTrue(ssml.contains("rate='+20%'"))
        assertTrue(ssml.contains("pitch='-5Hz'"))
        assertTrue(ssml.contains("A &amp; B &lt; C &gt; &quot;D&quot; &apos;E&apos;"))
    }

    @Test
    fun `extracts audio payload from binary websocket frame`() {
        val header = "X-RequestId:123\r\nContent-Type:audio/mpeg\r\nPath:audio\r\n"
            .toByteArray(StandardCharsets.UTF_8)
        val payload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val frame = byteArrayOf(((header.size shr 8) and 0xFF).toByte(), (header.size and 0xFF).toByte()) +
            header + payload

        val extracted = EdgeTtsProtocol.extractAudioPayloadFromBinaryFrame(frame)
        assertNotNull(extracted)
        assertArrayEquals(payload, extracted)
    }

    @Test
    fun `parses word boundary metadata and builds lrc timeline`() {
        val textFrame = "X-RequestId:123\r\nPath:audio.metadata\r\n\r\n" +
            """{"Metadata":[{"Type":"SentenceBoundary","Data":{"Offset":15000000,"Duration":8000000,"text":{"Text":"第一句。"}}}]}"""
        val marks = EdgeTtsProtocol.parseBoundaryMetadata(textFrame)
        assertEquals(1, marks.size)
        assertEquals(1500L, marks[0].offsetMs)

        val lrc = LrcTimelineBuilder.buildFromTimedLines(
            listOf(
                TimedTextLine(0L, "开篇"),
                TimedTextLine(65_430L, "第二段")
            )
        )
        assertEquals("[00:00.00]开篇\n[01:05.43]第二段", lrc)
    }
}
