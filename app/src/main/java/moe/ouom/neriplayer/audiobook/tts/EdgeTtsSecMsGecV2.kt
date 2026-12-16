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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.floor

internal object EdgeTtsSecMsGecV2 {
    private const val WIN_EPOCH_OFFSET_SECONDS = 11_644_473_600L
    private const val TICKS_PER_SECOND = 10_000_000L
    private const val U32_MASK = 0xFFFF_FFFFL

    private val secureRandom = SecureRandom()

    @Volatile
    private var clockSkewSeconds: Double = 0.0

    private val sha256Initial = longArrayOf(
        0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
        0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L
    )

    private val sha256State = longArrayOf(
        0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
        0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L
    )

    private val sha256Schedule = longArrayOf(
        0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL,
        0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L, 0xF9E70AB6L,
        0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L,
        0xD258B060L, 0x72766564L
    )

    private val sha256RoundConstants = longArrayOf(
        0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L, 0x3956C25BL, 0x59F111F1L, 0x923F82A4L, 0xAB1C5ED5L,
        0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L, 0x72BE5D74L, 0x80DEB1FEL, 0x9BDC06A7L, 0xC19BF174L,
        0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL, 0x2DE92C6FL, 0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL,
        0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L, 0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L,
        0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL, 0x53380D13L, 0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L,
        0xA2BFE8A1L, 0xA81A664BL, 0xC24B8B70L, 0xC76C51A3L, 0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L,
        0x19A4C116L, 0x1E376C08L, 0x2748774CL, 0x34B0BCB5L, 0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
        0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L, 0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L, 0xC67178F2L
    )

    private const val SHA256_ADJUSTMENT = 0xC9DC06A7L
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80L
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0L

    private val sha256BlockConstants = sha256RoundConstants.copyOf().apply {
        this[14] = SHA256_ADJUSTMENT
    }

    private val cs64CoeffA = longArrayOf(
        0xE82E91B1L, 0x44DE24C6L, 0x3BEB65BCL, 0xC89C5933L,
        0x8D1EC211L, 0x314EF5D5L, 0xE92491B1L, 0xF0A5B9D5L,
        0x06064CF3L, 0xDA79FA60L, 0xBED20560L, 0x89F9C9F8L,
        0x35FA38C6L, 0xCB49E3C6L
    )

    private val cs64CoeffB = longArrayOf(
        0xB32700D0L, 0x88DFF51DL, 0x29514038L, 0xB328CBDFL,
        0xD405B4D5L, 0x26E55F3CL, 0x607801C6L, 0x82B2C1FBL,
        0xFA51A3DAL, 0x207CC464L, 0x3C3C74F3L, 0xD2D14B61L,
        0xBB04A2C1L, 0xC5626167L
    )

    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1AL
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000L

    fun currentAdjustedUnixSeconds(): Double =
        (System.currentTimeMillis() / 1000.0) + clockSkewSeconds

    fun resetClockSkewForTest() {
        clockSkewSeconds = 0.0
    }

    fun getClockSkewSeconds(): Double = clockSkewSeconds

    fun adjustClockSkewFromHttpDate(
        serverDateHeader: String?,
        clientUnixSeconds: Double = currentAdjustedUnixSeconds()
    ): Boolean {
        val parsedSeconds = parseRfc2616DateSeconds(serverDateHeader) ?: return false
        clockSkewSeconds += (parsedSeconds - clientUnixSeconds)
        return true
    }

    fun parseRfc2616DateSeconds(dateHeader: String?): Double? {
        val raw = dateHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val patterns = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                    isLenient = true
                }.parse(raw)
            }.getOrNull()
            if (parsed != null) {
                return parsed.time / 1000.0
            }
        }
        return null
    }

    fun generateMuid(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02X".format(it) }
    }

    fun generateSecMsGecV2(
        unixSeconds: Double = currentAdjustedUnixSeconds(),
        trustedClientToken: String = EdgeTtsProtocol.TRUSTED_CLIENT_TOKEN
    ): String {
        val wholeSeconds = floor(unixSeconds).toLong()
        var windowsSeconds = wholeSeconds + WIN_EPOCH_OFFSET_SECONDS
        windowsSeconds -= Math.floorMod(windowsSeconds, 300L)
        val ticks = windowsSeconds * TICKS_PER_SECOND
        val inputBytes = "${ticks}$trustedClientToken".toByteArray(StandardCharsets.US_ASCII)
        val shaBytes = sha256Digest(inputBytes)
        val (csLow, csHigh) = cs64Digest(inputBytes, shaBytes)
        val csBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt((csLow and U32_MASK).toInt())
            .putInt((csHigh and U32_MASK).toInt())
            .array()
        return "${toUpperHex(csBuf)}-${toUpperHex(shaBytes)}"
    }

    private fun toUpperHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it) }

    private fun rotr32(value: Long, bits: Int): Long {
        val v = value and U32_MASK
        return ((v ushr bits) or (v shl (32 - bits))) and U32_MASK
    }

    private fun rol16(value: Long): Long {
        val v = value and U32_MASK
        return ((v shl 16) or (v ushr 16)) and U32_MASK
    }

    private fun sigma0(value: Long): Long =
        rotr32(value, 7) xor rotr32(value, 18) xor ((value and U32_MASK) ushr 3)

    private fun sigma1(value: Long): Long =
        rotr32(value, 17) xor rotr32(value, 19) xor ((value and U32_MASK) ushr 10)

    private fun expandSha256Schedule(words: LongArray, firstWord: Int) {
        for (i in firstWord until 64) {
            val s1 = sigma1(words[i - 2])
            val s0 = sigma0(words[i - 15])
            words[i] = (s1 + words[i - 7] + s0 + words[i - 16]) and U32_MASK
        }
    }

    private fun sha256Rounds(state: LongArray, words: LongArray, firstRound: Int): LongArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) sha256BlockConstants else sha256RoundConstants
        for (i in firstRound until 64) {
            val capS1 = rotr32(e, 6) xor rotr32(e, 11) xor rotr32(e, 25)
            val ch = g xor (e and (f xor g))
            val t1 = (h + capS1 + ch + constants[i] + words[i]) and U32_MASK
            val capS0 = rotr32(a, 2) xor rotr32(a, 13) xor rotr32(a, 22)
            val maj = (a and b) or (c and (a or b))
            val t2 = (capS0 + maj) and U32_MASK
            h = g
            g = f
            f = e
            e = (d + t1) and U32_MASK
            d = c
            c = b
            b = a
            a = (t1 + t2) and U32_MASK
        }
        return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(salt: ByteArray): LongArray {
        val words = LongArray(64)
        words[14] = ((salt[0].toLong() and 0xFFL) shl 16) or
            ((salt[1].toLong() and 0xFFL) shl 8) or
            (salt[2].toLong() and 0xFFL)
        words[15] = ((salt[3].toLong() and 0xFFL) shl 24) or
            ((salt[4].toLong() and 0xFFL) shl 16) or
            ((salt[5].toLong() and 0xFFL) shl 8) or
            (salt[6].toLong() and 0xFFL)
        for (i in 16 until 30) {
            var v = sha256Schedule[i - 16]
            val s1 = sigma1(words[i - 2])
            v += if (i == 16) s1 xor SHA256_SIGMA1_ADJUSTMENT else s1
            v += words[i - 7]
            val s0 = sigma0(words[i - 15])
            v += if (i == 29) s0 xor SHA256_SIGMA0_ADJUSTMENT else s0
            words[i] = v and U32_MASK
        }
        words[30] = (
            sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
                SHA256_ADJUSTMENT - sha256RoundConstants[14]
            ) and U32_MASK
        expandSha256Schedule(words, 31)
        val working = sha256Rounds(sha256State, words, 14)
        return LongArray(8) { idx -> (sha256Initial[idx] + working[idx]) and U32_MASK }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token payload must contain at least 7 bytes" }
        val totalLen = 57L + data.size.toLong()
        val padZeros = Math.floorMod(55L - totalLen, 64L).toInt()
        val restLen = data.size - 7
        val padded = ByteArray(restLen + 1 + padZeros + 8)
        System.arraycopy(data, 7, padded, 0, restLen)
        padded[restLen] = 0x80.toByte()
        val bitLen = totalLen * 8L
        ByteBuffer.wrap(padded, padded.size - 8, 8).order(ByteOrder.BIG_ENDIAN).putLong(bitLen)

        val state = sha256Init(data.copyOfRange(0, 7))
        val words = LongArray(64)
        var offset = 0
        while (offset < padded.size) {
            for (i in 0 until 16) {
                val base = offset + i * 4
                words[i] = ((padded[base].toLong() and 0xFFL) shl 24) or
                    ((padded[base + 1].toLong() and 0xFFL) shl 16) or
                    ((padded[base + 2].toLong() and 0xFFL) shl 8) or
                    (padded[base + 3].toLong() and 0xFFL)
            }
            expandSha256Schedule(words, 16)
            val working = sha256Rounds(state, words, 0)
            for (i in 0 until 8) {
                state[i] = (state[i] + working[i]) and U32_MASK
            }
            offset += 64
        }
        val out = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
        state.forEach { out.putInt((it and U32_MASK).toInt()) }
        return out.array()
    }

    private fun wordsLe4Even(data: ByteArray): LongArray {
        val paddedLen = ((data.size + 3) / 4) * 4
        val padded = ByteArray(paddedLen)
        System.arraycopy(data, 0, padded, 0, data.size)
        val rawWords = paddedLen / 4
        val evenWords = if (rawWords % 2 == 1) rawWords + 1 else rawWords
        return LongArray(evenWords) { idx ->
            if (idx < rawWords) readU32Le(padded, idx * 4) else 0L
        }
    }

    private fun readU32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun cs64Digest(data: ByteArray, shaDigest: ByteArray): Pair<Long, Long> {
        val keyA = readU32Le(shaDigest, 0) or 1L
        val keyB = readU32Le(shaDigest, 4) or 1L
        val factorA = (keyA * CS64_FACTOR) and U32_MASK
        val factorB = (keyB * CS64_FACTOR) and U32_MASK

        val prefixed = ByteArray(data.size + 1)
        System.arraycopy(data, 0, prefixed, 1, data.size)
        val dataWords = wordsLe4Even(prefixed)

        val totalLen = cs64CoeffA.size + dataWords.size
        val terms = LongArray(totalLen)
        val offsets = LongArray(totalLen)
        for (i in cs64CoeffA.indices) {
            val factor = if (i % 2 == 0) factorA else factorB
            terms[i] = (cs64CoeffA[i] * factor) and U32_MASK
            offsets[i] = cs64CoeffB[i]
        }
        for (i in dataWords.indices) {
            val w = dataWords[i]
            var term = (w * if (i % 2 == 0) keyA else keyB) and U32_MASK
            var off = (rol16(w) * if (i % 2 == 0) 0xEF0569FBL else 0xC31713DBL) and U32_MASK
            if (i == 0) {
                term = (term + CS64_ADJUSTMENT0 * factorA) and U32_MASK
                off = (off + CS64_ADJUSTMENT1) and U32_MASK
            }
            val pos = cs64CoeffA.size + i
            terms[pos] = term
            offsets[pos] = off
        }
        return foldCs64Pairs(terms, offsets, keyA, keyB)
    }

    private fun foldCs64Pairs(
        terms: LongArray,
        offsets: LongArray,
        keyA: Long,
        keyB: Long
    ): Pair<Long, Long> {
        var swapAcc = 0L
        var swapLast = 0L
        var state = 0L
        var acc = 0L
        var i = 0
        while (i < terms.size) {
            val x = terms[i]
            val y = terms[i + 1]
            val t1 = rol16((offsets[i] + x) and U32_MASK)
            val q1 = (t1 * 0x76F50F34L) and U32_MASK
            swapAcc = (swapAcc + ((rol16(q1) * 0xC3EFEA97L + q1) and U32_MASK)) and U32_MASK

            val t2 = rol16((offsets[i + 1] + y) and U32_MASK)
            val q2 = (t2 * 0x1881CE3CL) and U32_MASK
            swapLast = (rol16(q2) * 0x35BD1EC9L + q2) and U32_MASK
            swapAcc = (swapAcc + swapLast) and U32_MASK

            state = (state * keyA + x) and U32_MASK
            state = (rol16(state) * 0xCF98B111L) and U32_MASK
            state = (rol16(state) * 0x87085B9FL) and U32_MASK
            state = (rol16(state) * 0x12CEB96DL) and U32_MASK
            state = (rol16(state) * 0x257E1D83L) and U32_MASK
            acc = (acc + state) and U32_MASK

            var tb = (state * keyB + y) and U32_MASK
            tb = (rol16(tb) * 0xA27416F5L) and U32_MASK
            tb = (rol16(tb) * 0xD38396FFL) and U32_MASK
            state = (rol16((rol16(tb) * 0x7C932B89L) and U32_MASK) * 0xBFA49F69L) and U32_MASK
            acc = (acc + state) and U32_MASK
            i += 2
        }
        return Pair((swapLast xor state) and U32_MASK, (swapAcc xor acc) and U32_MASK)
    }
}
