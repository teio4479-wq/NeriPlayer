package moe.ouom.neriplayer.audiobook.playback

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

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.BufferedReader
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

internal class AudiobookLocalHttpServer(
    private val chapterResolver: suspend (bookId: String, chapterIndex: Int, signature: String) -> SynthesizedAudioChapter?
) {
    private val sessionToken: String = UUID.randomUUID().toString().replace("-", "")
    private val threadCounter = AtomicInteger(1)
    private val executor: ExecutorService = Executors.newCachedThreadPool(
        ThreadFactory { runnable ->
            Thread(runnable, "AudiobookHttp-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    )

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = -1

    @Synchronized
    fun ensureStarted(): Int {
        val currentSocket = serverSocket
        if (currentSocket != null && !currentSocket.isClosed && boundPort > 0) {
            return boundPort
        }
        val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = socket
        boundPort = socket.localPort
        executor.execute { acceptLoop(socket) }
        return boundPort
    }

    fun buildChapterUrl(bookId: String, chapterIndex: Int, signature: String): String {
        val port = ensureStarted()
        return "http://127.0.0.1:$port/audiobook/audio" +
            "?token=$sessionToken&bookId=$bookId&chapter=$chapterIndex&sig=$signature"
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                executor.execute { handleClient(client) }
            } catch (_: Exception) {
                if (socket.isClosed) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = 30_000
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
                val requestLine = reader.readLine() ?: return
                val headers = readHeaders(reader)
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeStatus(socket.getOutputStream(), "400 Bad Request")
                    return
                }
                val method = parts[0].uppercase()
                if (method != "GET" && method != "HEAD") {
                    writeStatus(socket.getOutputStream(), "405 Method Not Allowed")
                    return
                }
                serveAudioRequest(socket.getOutputStream(), method, parts[1], headers["range"])
            }
        } catch (_: SocketException) {
            // ExoPlayer seeking/pausing/switching closes client sockets mid-transfer; normal and non-fatal.
        } catch (_: EOFException) {
            // Client closed connection before transfer completed.
        } catch (_: IOException) {
            // Ignore transient loopback stream disconnect errors.
        } catch (t: Throwable) {
            NPLogger.e("NERI-AudiobookHTTP", "Unexpected error serving local audiobook audio", t)
        }
    }

    private fun readHeaders(reader: BufferedReader): Map<String, String> {
        val headers = hashMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        return headers
    }

    private fun serveAudioRequest(
        out: OutputStream,
        method: String,
        target: String,
        rangeHeader: String?
    ) {
        val query = parseQueryParams(target)
        if (query["token"] != sessionToken) {
            writeStatus(out, "403 Forbidden")
            return
        }
        val bookId = query["bookId"].orEmpty()
        val chapterIndex = query["chapter"]?.toIntOrNull()
        val signature = query["sig"].orEmpty()
        if (bookId.isBlank() || chapterIndex == null || signature.isBlank()) {
            writeStatus(out, "400 Bad Request")
            return
        }
        val synthesized = runCatching {
            runBlocking { chapterResolver(bookId, chapterIndex, signature) }
        }.onFailure {
            NPLogger.e("NERI-AudiobookHTTP", "Failed resolving chapter $bookId#$chapterIndex", it)
        }.getOrNull()

        val file = synthesized?.audioFile
        if (synthesized == null || file == null || !file.exists() || file.length() <= 0L) {
            writeStatus(out, "404 Not Found")
            return
        }
        sendFileResponse(out, method, file, synthesized.mimeType, rangeHeader)
    }

    private fun sendFileResponse(
        out: OutputStream,
        method: String,
        file: File,
        mimeType: String,
        rangeHeader: String?
    ) {
        val totalLen = file.length()
        val range = parseByteRange(rangeHeader, totalLen)
        if (rangeHeader != null && range == null) {
            out.write(
                ("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalLen\r\nConnection: close\r\n\r\n")
                    .toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()
            return
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (totalLen - 1L)
        val contentLen = (end - start + 1L).coerceAtLeast(0L)
        val status = if (range != null) "206 Partial Content" else "200 OK"
        val headerText = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: ").append(mimeType).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: ").append(contentLen).append("\r\n")
            if (range != null) {
                append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(totalLen).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
        if (method == "GET" && contentLen > 0L) {
            streamFileRange(file, start, contentLen, out)
        }
        out.flush()
    }

    private fun streamFileRange(file: File, start: Long, length: Long, out: OutputStream) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(16 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = raf.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun parseByteRange(rangeHeader: String?, totalLen: Long): Pair<Long, Long>? {
        if (rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=")) return null
        val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        val start = startPart.toLongOrNull() ?: return null
        val end = endPart.toLongOrNull()?.coerceAtMost(totalLen - 1L) ?: (totalLen - 1L)
        if (start < 0L || start > end || start >= totalLen) return null
        return start to end
    }

    private fun parseQueryParams(target: String): Map<String, String> {
        val rawQuery = target.substringAfter('?', "")
        if (rawQuery.isEmpty()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
            val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
            key to value
        }.toMap()
    }

    private fun writeStatus(out: OutputStream, status: String) {
        runCatching {
            out.write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }
    }
}
