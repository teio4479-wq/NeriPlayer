package moe.ouom.neriplayer.audiobook.tts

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

import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

data class EdgeBoundaryMark(
    val type: String,
    val offsetMs: Long,
    val durationMs: Long,
    val text: String
)

internal object EdgeTtsProtocol {
    const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    const val CHROMIUM_FULL_VERSION = "130.0.2849.68"
    const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
    const val ORIGIN_HEADER = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0"

    private const val WIN_EPOCH_OFFSET_SECONDS = 11_644_473_600L
    private const val TICKS_PER_SECOND = 10_000_000L

    fun generateSecMsGecToken(nowMillis: Long = System.currentTimeMillis()): String {
        val unixSeconds = nowMillis / 1000L
        var windowsSeconds = unixSeconds + WIN_EPOCH_OFFSET_SECONDS
        windowsSeconds -= windowsSeconds % 300L
        val ticks = windowsSeconds * TICKS_PER_SECOND
        val payload = "${ticks}$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(StandardCharsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    fun buildWebSocketUrl(
        connectionId: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val secMsGec = generateSecMsGecToken(nowMillis)
        return "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connectionId"
    }

    fun formatJsDate(nowMillis: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        formatter.timeZone = TimeZone.getTimeZone("UTC")
        return formatter.format(Date(nowMillis))
    }

    fun buildSpeechConfigMessage(nowMillis: Long = System.currentTimeMillis()): String {
        val timestamp = formatJsDate(nowMillis)
        val body = """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"true","wordBoundaryEnabled":"true"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
        return "X-Timestamp:$timestamp\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n$body"
    }

    fun buildSsmlMessage(
        requestId: String,
        voiceId: String,
        rate: Float,
        pitch: Float,
        text: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val timestamp = formatJsDate(nowMillis)
        val ratePercent = ((rate.coerceIn(0.5f, 2.0f) - 1.0f) * 100f).roundToInt()
        val pitchHz = ((pitch.coerceIn(0.5f, 1.5f) - 1.0f) * 50f).roundToInt()
        val rateStr = if (ratePercent >= 0) "+$ratePercent%" else "$ratePercent%"
        val pitchStr = if (pitchHz >= 0) "+${pitchHz}Hz" else "${pitchHz}Hz"
        val escapedText = escapeXml(text)
        val lang = voiceId.split('-').take(2).joinToString("-").ifBlank { "zh-CN" }
        val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='$lang'>" +
            "<voice name='$voiceId'>" +
            "<prosody pitch='$pitchStr' rate='$rateStr' volume='+0%'>$escapedText</prosody>" +
            "</voice></speak>"
        return "X-RequestId:$requestId\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:${timestamp}Z\r\nPath:ssml\r\n\r\n$ssml"
    }

    fun escapeXml(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    fun extractAudioPayloadFromBinaryFrame(bytes: ByteArray): ByteArray? {
        if (bytes.size < 2) return null
        val headerLen = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        val headerEnd = 2 + headerLen
        if (headerEnd > bytes.size) return null
        val header = String(bytes, 2, headerLen, StandardCharsets.UTF_8)
        if (!header.contains("Path:audio", ignoreCase = true)) return null
        return bytes.copyOfRange(headerEnd, bytes.size)
    }

    fun isTurnEndMessage(textFrame: String): Boolean =
        textFrame.contains("Path:turn.end", ignoreCase = true)

    fun parseBoundaryMetadata(textFrame: String): List<EdgeBoundaryMark> {
        if (!textFrame.contains("Path:audio.metadata", ignoreCase = true)) return emptyList()
        val bodyIndex = textFrame.indexOf("\r\n\r\n").takeIf { it >= 0 }
            ?: textFrame.indexOf("\n\n").takeIf { it >= 0 }
            ?: return emptyList()
        val jsonText = textFrame.substring(bodyIndex).trim()
        if (jsonText.isEmpty()) return emptyList()
        return runCatching {
            val root = JSONObject(jsonText)
            val metadata = root.optJSONArray("Metadata") ?: return emptyList()
            buildList {
                for (i in 0 until metadata.length()) {
                    val item = metadata.optJSONObject(i) ?: continue
                    val type = item.optString("Type")
                    if (type != "WordBoundary" && type != "SentenceBoundary") continue
                    val data = item.optJSONObject("Data") ?: continue
                    val offsetMs = data.optLong("Offset", -1L) / 10_000L
                    val durationMs = data.optLong("Duration", 0L) / 10_000L
                    val text = data.optJSONObject("text")?.optString("Text").orEmpty()
                    if (offsetMs >= 0L && text.isNotBlank()) {
                        add(EdgeBoundaryMark(type, offsetMs, durationMs, text))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}
