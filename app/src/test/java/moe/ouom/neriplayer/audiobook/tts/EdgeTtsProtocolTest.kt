package moe.ouom.neriplayer.audiobook.tts

import moe.ouom.neriplayer.audiobook.audio.LrcTimelineBuilder
import moe.ouom.neriplayer.audiobook.audio.TimedTextLine
import moe.ouom.neriplayer.audiobook.schema.AudiobookTtsSettings
import moe.ouom.neriplayer.audiobook.schema.EdgeVoiceCatalog
import moe.ouom.neriplayer.audiobook.schema.TtsEngineKind
import moe.ouom.neriplayer.audiobook.schema.cacheSignature
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class EdgeTtsProtocolTest {

    @After
    fun resetSkew() {
        EdgeTtsSecMsGecV2.resetClockSkewForTest()
    }

    @Test
    fun `matches upstream v2 Sec-MS-GEC golden vectors and five-minute window`() {
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeTtsSecMsGecV2.generateSecMsGecV2(1_700_000_000.0)
        )
        assertEquals(
            "0919602B5750900A-EC9DD394F23CB5635CF62A0E8E24136DCD32B26D10C543B10082E482D7516397",
            EdgeTtsSecMsGecV2.generateSecMsGecV2(1_700_000_100.0)
        )
        assertEquals(
            EdgeTtsSecMsGecV2.generateSecMsGecV2(1_700_000_100.0),
            EdgeTtsSecMsGecV2.generateSecMsGecV2(1_700_000_399.0)
        )
    }

    @Test
    fun `builds v2 websocket url and required muid cookie headers`() {
        val url = EdgeTtsProtocol.buildWebSocketUrl("abc123", 1_700_000_000.0)
        assertTrue(url.contains("Sec-MS-GEC=2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2"))
        assertTrue(url.contains("Sec-MS-GEC-Version=2-143.0.3650.75"))
        assertTrue(url.contains("ConnectionId=abc123"))

        val muid = EdgeTtsSecMsGecV2.generateMuid()
        assertTrue(Regex("[0-9A-F]{32}").matches(muid))
        val headers = EdgeTtsProtocol.buildWebSocketHeaders(muid)
        assertEquals("muid=$muid;", headers["Cookie"])
        assertEquals(EdgeTtsProtocol.ORIGIN_HEADER, headers["Origin"])
        assertTrue(headers["User-Agent"].orEmpty().contains("Edg/143.0.0.0"))
    }

    @Test
    fun `adjusts clock skew from RFC 2616 Date header on 403`() {
        EdgeTtsSecMsGecV2.resetClockSkewForTest()
        val parsed = EdgeTtsSecMsGecV2.parseRfc2616DateSeconds("Tue, 14 Nov 2023 22:13:20 GMT")
        assertNotNull(parsed)
        assertEquals(1_700_000_000.0, parsed!!, 0.001)

        val adjusted = EdgeTtsSecMsGecV2.adjustClockSkewFromHttpDate(
            serverDateHeader = "Tue, 14 Nov 2023 22:13:20 GMT",
            clientUnixSeconds = 1_699_999_900.0
        )
        assertTrue(adjusted)
        assertEquals(100.0, EdgeTtsSecMsGecV2.getClockSkewSeconds(), 0.001)
    }

    @Test
    fun `escapes xml special characters and strips control chars in ssml`() {
        val ssml = EdgeTtsProtocol.buildSsmlMessage(
            requestId = "req1",
            voiceId = "zh-CN-YunxiNeural",
            rate = 1.2f,
            pitch = 0.9f,
            text = "A\u000C& B < C > \"D\" 'E'",
            nowMillis = 1_700_000_000_000L
        )
        assertTrue(ssml.contains("rate='+20%'"))
        assertTrue(ssml.contains("pitch='-5Hz'"))
        assertFalse(ssml.contains('\u000C'))
        assertTrue(ssml.contains("A &amp; B &lt; C &gt; &quot;D&quot; &apos;E&apos;"))
    }

    @Test
    fun `extracts audio payload and ignores empty termination binary frames`() {
        val header = "X-RequestId:123\r\nContent-Type:audio/mpeg\r\nPath:audio\r\n"
            .toByteArray(StandardCharsets.UTF_8)
        val payload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val frame = byteArrayOf(((header.size shr 8) and 0xFF).toByte(), (header.size and 0xFF).toByte()) +
            header + payload

        val extracted = EdgeTtsProtocol.extractAudioPayloadFromBinaryFrame(frame)
        assertNotNull(extracted)
        assertArrayEquals(payload, extracted)

        val emptyEndFrame = byteArrayOf(((header.size shr 8) and 0xFF).toByte(), (header.size and 0xFF).toByte()) +
            header
        assertNull(EdgeTtsProtocol.extractAudioPayloadFromBinaryFrame(emptyEndFrame))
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

    @Test
    fun `google tts validator accepts mp3 and rejects html or json error payloads`() {
        val fakeMp3 = ByteArray(512).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0xF3.toByte()
            this[2] = 0x84.toByte()
            this[3] = 0xC4.toByte()
        }
        val htmlErr = ("<!DOCTYPE html><html><body>blocked " + "x".repeat(200) + "</body></html>")
            .toByteArray(StandardCharsets.UTF_8)
        val jsonErr = ("{\"error\":\"bad\" " + " ".repeat(200) + "}")
            .toByteArray(StandardCharsets.UTF_8)

        assertTrue(GoogleTranslateTtsSynthesizer.isValidAudioPayload("audio/mpeg", fakeMp3))
        assertFalse(GoogleTranslateTtsSynthesizer.isValidAudioPayload("text/html", fakeMp3))
        assertFalse(GoogleTranslateTtsSynthesizer.isValidAudioPayload("audio/mpeg", htmlErr))
        assertFalse(GoogleTranslateTtsSynthesizer.isValidAudioPayload("application/json", jsonErr))
    }

    @Test
    fun `applies storytelling prosody offsets and clamps extreme ssml bounds`() {
        val storySsml = EdgeTtsProtocol.buildSsmlMessage(
            requestId = "req2",
            voiceId = "zh-TW-YunJheNeural",
            rate = 1.0f,
            pitch = 1.0f,
            text = "话分两头，且听下回分解。",
            nowMillis = 1_700_000_000_000L,
            pitchOffsetHz = -8,
            rateOffsetPercent = -4,
            localeHint = "zh-TW"
        )
        assertTrue(storySsml.contains("xml:lang='zh-TW'"))
        assertTrue(storySsml.contains("rate='-4%'"))
        assertTrue(storySsml.contains("pitch='-8Hz'"))

        val clampedSsml = EdgeTtsProtocol.buildSsmlMessage(
            requestId = "req3",
            voiceId = "en-US-BrianMultilingualNeural",
            rate = 0.5f,
            pitch = 0.5f,
            text = "测试极值钳位",
            nowMillis = 1_700_000_000_000L,
            pitchOffsetHz = -20,
            rateOffsetPercent = -20,
            localeHint = "zh-CN"
        )
        assertTrue(clampedSsml.contains("xml:lang='zh-CN'"))
        assertTrue(clampedSsml.contains("rate='-50%'"))
        assertTrue(clampedSsml.contains("pitch='-30Hz'"))
    }

    @Test
    fun `resolves storytelling catalog presets and differentiates cache signatures`() {
        val pingShu = EdgeVoiceCatalog.findByPresetOrVoiceId("story_yunjian", "zh-CN-YunjianNeural")
        assertEquals("story_yunjian", pingShu.presetId)
        assertEquals(-10, pingShu.pitchOffsetHz)

        val fallbackByVoice = EdgeVoiceCatalog.findByPresetOrVoiceId("story_yunjian", "zh-CN-XiaoyiNeural")
        assertEquals("zh-CN-XiaoyiNeural", fallbackByVoice.id)

        val s1 = AudiobookTtsSettings(edgePresetId = "story_yunjian", edgeVoiceId = "zh-CN-YunjianNeural")
        val s2 = s1.copy(storytellingPauseEnabled = false)
        val s3 = s1.copy(engine = TtsEngineKind.CUSTOM_HTTP, selectedImportedVoiceId = "voice_01")
        val s4 = s1.copy(engine = TtsEngineKind.SYSTEM_ANDROID, systemEnginePackage = "com.example.multitts")

        assertNotEquals(s1.cacheSignature(), s2.cacheSignature())
        assertNotEquals(s1.cacheSignature(), s3.cacheSignature())
        assertNotEquals(s1.cacheSignature(), s4.cacheSignature())
    }
}
