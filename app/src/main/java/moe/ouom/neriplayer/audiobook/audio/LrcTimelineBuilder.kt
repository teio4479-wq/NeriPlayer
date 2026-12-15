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

import java.util.Locale

data class TextSynthesisChunk(
    val index: Int,
    val lines: List<String>,
    val combinedText: String
)

data class TimedTextLine(
    val startTimeMs: Long,
    val text: String
)

internal object LrcTimelineBuilder {
    private val sentenceSplitRegex = Regex("""(?<=[。！？!?；;…])\s*""")

    fun splitIntoSynthesisChunks(
        paragraphs: List<String>,
        maxCharsPerChunk: Int = 420
    ): List<TextSynthesisChunk> {
        val units = expandOversizedParagraphs(paragraphs, maxCharsPerChunk)
        if (units.isEmpty()) return emptyList()
        val chunks = mutableListOf<TextSynthesisChunk>()
        val currentLines = mutableListOf<String>()
        var currentLen = 0
        for (unit in units) {
            val nextLen = currentLen + unit.length + if (currentLines.isEmpty()) 0 else 1
            if (currentLines.isNotEmpty() && nextLen > maxCharsPerChunk) {
                chunks += TextSynthesisChunk(
                    index = chunks.size,
                    lines = currentLines.toList(),
                    combinedText = currentLines.joinToString("\n")
                )
                currentLines.clear()
                currentLen = 0
            }
            currentLines += unit
            currentLen += unit.length + 1
        }
        if (currentLines.isNotEmpty()) {
            chunks += TextSynthesisChunk(
                index = chunks.size,
                lines = currentLines.toList(),
                combinedText = currentLines.joinToString("\n")
            )
        }
        return chunks
    }

    private fun expandOversizedParagraphs(
        paragraphs: List<String>,
        maxCharsPerChunk: Int
    ): List<String> {
        val out = mutableListOf<String>()
        for (raw in paragraphs) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.length <= maxCharsPerChunk) {
                out += trimmed
                continue
            }
            val sentences = trimmed.split(sentenceSplitRegex).filter { it.isNotBlank() }
            if (sentences.size <= 1) {
                out += trimmed.chunked(maxCharsPerChunk)
            } else {
                sentences.forEach { sentence ->
                    if (sentence.length <= maxCharsPerChunk) out += sentence
                    else out += sentence.chunked(maxCharsPerChunk)
                }
            }
        }
        return out
    }

    fun distributeChunkTimeline(
        lines: List<String>,
        chunkStartMs: Long,
        chunkDurationMs: Long
    ): List<TimedTextLine> {
        if (lines.isEmpty()) return emptyList()
        val safeDuration = chunkDurationMs.coerceAtLeast(lines.size * 200L)
        val totalWeight = lines.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
        var cursorMs = chunkStartMs
        return lines.map { line ->
            val timed = TimedTextLine(startTimeMs = cursorMs, text = line)
            val weight = line.length.coerceAtLeast(1)
            cursorMs += (safeDuration * weight) / totalWeight
            timed
        }
    }

    fun formatLrcTimestamp(ms: Long): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val centiseconds = (safeMs % 1000L) / 10L
        return String.format(Locale.US, "[%02d:%02d.%02d]", minutes, seconds, centiseconds)
    }

    fun buildFromTimedLines(lines: List<TimedTextLine>): String =
        lines
            .filter { it.text.isNotBlank() }
            .joinToString("\n") { line ->
                "${formatLrcTimestamp(line.startTimeMs)}${line.text.replace('\n', ' ')}"
            }

    fun buildFallbackPlainLrc(paragraphs: List<String>): String =
        paragraphs
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}
