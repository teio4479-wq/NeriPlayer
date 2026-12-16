package moe.ouom.neriplayer.audiobook.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory

class AudioSegmentMergerTest {

    @Test
    fun `strips id3v2 header only on subsequent mp3 segments`() {
        val dir = createTempDirectory("mp3_merge_test").toFile()
        try {
            val id3Header = byteArrayOf(
                'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
                3, 0, 0, 0, 0, 0, 4,
                1, 2, 3, 4
            )
            val frame1 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x10)
            val frame2 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x20)
            val outFile = File(dir, "merged.mp3")

            AudioSegmentMerger.mergeMp3Segments(
                listOf(id3Header + frame1, id3Header + frame2),
                outFile
            )
            assertArrayEquals(id3Header + frame1 + frame2, outFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `merges wav segments and computes accurate duration`() {
        val dir = createTempDirectory("wav_merge_test").toFile()
        try {
            val sampleRate = 16000
            val byteRate = sampleRate * 2 // 16-bit mono = 32000 bytes/sec
            val halfSecPcm = ByteArray(16000) { 0x11 }
            val wav1 = File(dir, "part1.wav").apply { writeBytes(buildTestWav(sampleRate, byteRate, halfSecPcm)) }
            val wav2 = File(dir, "part2.wav").apply { writeBytes(buildTestWav(sampleRate, byteRate, halfSecPcm)) }
            val outWav = File(dir, "merged.wav")

            val durationMs = AudioSegmentMerger.mergeWavSegments(listOf(wav1, wav2), outWav)
            assertEquals(1000L, durationMs)
            assertEquals(1000L, AudioSegmentMerger.readWavDurationMs(outWav))
            assertEquals(44 + 32000, outWav.length().toInt())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `builds valid 24khz 48kbps mpeg2 silence frames matching ms target`() {
        assertEquals(0, AudioSegmentMerger.buildSilenceMp324k48kMono(0).size)

        // 504ms = 21 frames * 24ms; each frame is 144 bytes -> 3024 bytes.
        val silence = AudioSegmentMerger.buildSilenceMp324k48kMono(504)
        assertEquals(21 * 144, silence.size)
        for (frameIndex in 0 until 21) {
            val base = frameIndex * 144
            assertEquals(0xFF.toByte(), silence[base])
            assertEquals(0xF3.toByte(), silence[base + 1])
            assertEquals(0x64.toByte(), silence[base + 2])
            assertEquals(0xC4.toByte(), silence[base + 3])
        }
    }

    private fun buildTestWav(sampleRate: Int, byteRate: Int, pcm: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + pcm.size)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(pcm.size)
        buf.put(pcm)
        return buf.array()
    }
}
