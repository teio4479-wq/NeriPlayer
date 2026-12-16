package moe.ouom.neriplayer.audiobook.storage

import moe.ouom.neriplayer.audiobook.schema.CustomHttpPreset
import org.junit.Assert.assertEquals
import org.junit.Test

class AudiobookVoiceLibraryParserTest {

    @Test
    fun `parses single voice config json object with aliases`() {
        val raw = """
            {
              "name": "评书克隆音色",
              "preset": "gpt-sovits",
              "url": "http://127.0.0.1:9880/tts",
              "speaker": "pingshu.wav",
              "promptText": "话说天下大势，合久必分。",
              "format": "wav"
            }
        """.trimIndent()

        val parsed = AudiobookVoiceConfigParser.parseJsonProfiles(
            rawJson = raw,
            nowMs = 1000L,
            idGenerator = { "id_1" }
        )
        assertEquals(1, parsed.size)
        val profile = parsed.first()
        assertEquals("id_1", profile.id)
        assertEquals("评书克隆音色", profile.name)
        assertEquals(CustomHttpPreset.GPT_SOVITS, profile.apiPreset)
        assertEquals("http://127.0.0.1:9880/tts", profile.endpointUrl)
        assertEquals("pingshu.wav", profile.voiceIdOrSpeaker)
        assertEquals("话说天下大势，合久必分。", profile.referencePromptText)
        assertEquals("wav", profile.audioFormat)
    }

    @Test
    fun `parses json array and nested voices wrapper`() {
        val arrayJson = """
            [
              {"name": "FishA", "preset": "FISH_SPEECH", "endpointUrl": "https://api.fish.audio/v1/tts", "key": "sk-1"},
              {"name": "CosyB", "preset": "SILICONFLOW_COSYVOICE", "endpointUrl": "https://api.siliconflow.cn/v1/audio/speech", "voice": "FunAudioLLM/CosyVoice2-0.5B:alex"}
            ]
        """.trimIndent()

        var seq = 0
        val parsed = AudiobookVoiceConfigParser.parseJsonProfiles(
            rawJson = arrayJson,
            nowMs = 2000L,
            idGenerator = { "id_${++seq}" }
        )
        assertEquals(2, parsed.size)
        assertEquals(CustomHttpPreset.FISH_SPEECH, parsed[0].apiPreset)
        assertEquals("sk-1", parsed[0].apiKey)
        assertEquals(CustomHttpPreset.SILICONFLOW_COSYVOICE, parsed[1].apiPreset)
        assertEquals("FunAudioLLM/CosyVoice2-0.5B:alex", parsed[1].voiceIdOrSpeaker)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects empty or invalid voice config json`() {
        AudiobookVoiceConfigParser.parseJsonProfiles("   ")
    }
}
