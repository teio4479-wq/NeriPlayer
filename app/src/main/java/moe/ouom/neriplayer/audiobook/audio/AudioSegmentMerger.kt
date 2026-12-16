package moe.ouom.neriplayer.audiobook.audio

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

import android.media.MediaMetadataRetriever
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object AudioSegmentMerger {
    private data class WavChunkInfo(
        val formatBytes: ByteArray,
        val byteRate: Int,
        val pcmData: ByteArray
    )

    fun stripLeadingId3v2(mp3Bytes: ByteArray): ByteArray {
        if (mp3Bytes.size < 10) return mp3Bytes
        if (mp3Bytes[0] == 'I'.code.toByte() &&
            mp3Bytes[1] == 'D'.code.toByte() &&
            mp3Bytes[2] == '3'.code.toByte()
        ) {
            val tagSize = ((mp3Bytes[6].toInt() and 0x7F) shl 21) or
                ((mp3Bytes[7].toInt() and 0x7F) shl 14) or
                ((mp3Bytes[8].toInt() and 0x7F) shl 7) or
                (mp3Bytes[9].toInt() and 0x7F)
            val offset = 10 + tagSize
            if (offset in 10 until mp3Bytes.size) {
                return mp3Bytes.copyOfRange(offset, mp3Bytes.size)
            }
        }
        return mp3Bytes
    }

    fun buildSilenceMp324k48kMono(durationMs: Int): ByteArray {
        if (durationMs <= 0) return ByteArray(0)
        // MPEG-2 Layer III, 48 kbps, 24000 Hz, Mono, no padding => 144 bytes / 24 ms per frame.
        val frameSize = 144
        val frameCount = ((durationMs + 12) / 24).coerceAtLeast(1)
        val out = ByteArray(frameSize * frameCount)
        for (i in 0 until frameCount) {
            val offset = i * frameSize
            out[offset] = 0xFF.toByte()
            out[offset + 1] = 0xF3.toByte()
            out[offset + 2] = 0x64.toByte()
            out[offset + 3] = 0xC4.toByte()
        }
        return out
    }

    fun mergeMp3Segments(segments: List<ByteArray>, outputFile: File) {
        outputFile.parentFile?.mkdirs()
        val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
        FileOutputStream(tempFile).use { fos ->
            segments.forEachIndexed { index, bytes ->
                if (bytes.isEmpty()) return@forEachIndexed
                val payload = if (index == 0) bytes else stripLeadingId3v2(bytes)
                fos.write(payload)
            }
            fos.flush()
        }
        if (outputFile.exists()) outputFile.delete()
        if (!tempFile.renameTo(outputFile)) {
            tempFile.copyTo(outputFile, overwrite = true)
            tempFile.delete()
        }
    }

    fun mergeWavSegments(wavFiles: List<File>, outputFile: File): Long {
        val parsed = wavFiles.mapNotNull(::parseWavFile)
        if (parsed.isEmpty()) {
            throw IllegalArgumentException("No valid WAV segments to merge")
        }
        val first = parsed.first()
        val totalPcmBytes = parsed.sumOf { it.pcmData.size }
        outputFile.parentFile?.mkdirs()
        val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
        FileOutputStream(tempFile).use { fos ->
            fos.write(buildWavHeader(first.formatBytes, totalPcmBytes))
            parsed.forEach { fos.write(it.pcmData) }
            fos.flush()
        }
        if (outputFile.exists()) outputFile.delete()
        if (!tempFile.renameTo(outputFile)) {
            tempFile.copyTo(outputFile, overwrite = true)
            tempFile.delete()
        }
        val byteRate = first.byteRate.coerceAtLeast(1)
        return (totalPcmBytes.toLong() * 1000L) / byteRate
    }

    fun readWavDurationMs(wavFile: File): Long {
        val info = parseWavFile(wavFile) ?: return 0L
        val byteRate = info.byteRate.coerceAtLeast(1)
        return (info.pcmData.size.toLong() * 1000L) / byteRate
    }

    fun probeDurationMs(audioFile: File, fallbackBitrateKbps: Int = 48): Long {
        if (audioFile.extension.equals("wav", ignoreCase = true)) {
            val wavMs = readWavDurationMs(audioFile)
            if (wavMs > 0L) return wavMs
        }
        val retrieverMs = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                FileInputStream(audioFile).use { fis ->
                    retriever.setDataSource(fis.fd)
                }
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrDefault(0L)
        if (retrieverMs > 0L) return retrieverMs
        val bytesPerSecond = (fallbackBitrateKbps.coerceAtLeast(16) * 1000L) / 8L
        return (audioFile.length() * 1000L) / bytesPerSecond
    }

    private fun parseWavFile(file: File): WavChunkInfo? {
        if (!file.exists() || file.length() < 44L) return null
        val bytes = file.readBytes()
        if (String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        var pos = 12
        var fmtChunk: ByteArray? = null
        val pcmOut = ByteArrayOutputStream()
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4)
            val chunkSize = ByteBuffer.wrap(bytes, pos + 4, 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .int
                .coerceAtLeast(0)
            val dataStart = pos + 8
            val dataEnd = (dataStart + chunkSize).coerceAtMost(bytes.size)
            if (chunkId == "fmt " && dataEnd - dataStart >= 16) {
                fmtChunk = bytes.copyOfRange(dataStart, dataStart + 16)
            } else if (chunkId == "data" && dataEnd > dataStart) {
                pcmOut.write(bytes, dataStart, dataEnd - dataStart)
            }
            pos = dataStart + chunkSize + (chunkSize and 1)
        }
        val fmt = fmtChunk ?: return null
        val byteRate = ByteBuffer.wrap(fmt, 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
        return WavChunkInfo(fmt, byteRate, pcmOut.toByteArray())
    }

    private fun buildWavHeader(fmt16Bytes: ByteArray, pcmDataSize: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + pcmDataSize)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.put(fmt16Bytes, 0, 16)
        header.put("data".toByteArray())
        header.putInt(pcmDataSize)
        return header.array()
    }
}
