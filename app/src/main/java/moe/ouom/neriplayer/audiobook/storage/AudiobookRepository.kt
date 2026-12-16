package moe.ouom.neriplayer.audiobook.storage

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

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.audiobook.audio.AudioSegmentMerger
import moe.ouom.neriplayer.audiobook.parser.NovelImportRouter
import moe.ouom.neriplayer.audiobook.parser.NovelTextCleaner
import moe.ouom.neriplayer.audiobook.schema.AudiobookChapterMeta
import moe.ouom.neriplayer.audiobook.schema.AudiobookRecord
import moe.ouom.neriplayer.audiobook.schema.SynthesizedAudioChapter
import java.io.File
import java.util.Locale
import java.util.UUID

class AudiobookRepository(private val context: Context) {
    private val appContext = context.applicationContext
    private val ioMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val rootDir = File(appContext.filesDir, "audiobooks").apply { mkdirs() }
    private val booksDir = File(rootDir, "books").apply { mkdirs() }
    private val cacheDir = File(rootDir, "cache").apply { mkdirs() }
    private val catalogFile = File(rootDir, "catalog.json")

    private val _booksFlow = MutableStateFlow(loadCatalogFromDisk())
    val booksFlow: StateFlow<List<AudiobookRecord>> = _booksFlow.asStateFlow()

    suspend fun importFromUri(
        uri: Uri,
        preferredDisplayName: String? = null
    ): AudiobookRecord = withContext(Dispatchers.IO) {
        val bookId = UUID.randomUUID().toString().take(12)
        val bookDir = File(booksDir, bookId)
        try {
            val parsed = NovelImportRouter.parseFromUri(appContext, uri, preferredDisplayName)
            bookDir.mkdirs()
            val coverPath = writeCoverIfPresent(bookDir, parsed.coverBytes, parsed.coverExtension)
            val chapterMetas = parsed.chapters.mapIndexed { index, chapter ->
                val fileName = String.format(Locale.US, "chapter_%04d.txt", index)
                File(bookDir, fileName).writeText(chapter.content)
                AudiobookChapterMeta(
                    index = index,
                    title = chapter.title,
                    charCount = chapter.content.length,
                    textFileName = fileName
                )
            }
            val sourceName = preferredDisplayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
            val record = AudiobookRecord(
                id = bookId,
                title = parsed.title,
                author = parsed.author,
                format = parsed.format,
                coverFilePath = coverPath,
                sourceFileName = sourceName,
                importedAtMs = System.currentTimeMillis(),
                chapters = chapterMetas
            )
            ioMutex.withLock {
                val updated = listOf(record) + _booksFlow.value
                persistCatalog(updated)
            }
            record
        } catch (oom: OutOfMemoryError) {
            bookDir.deleteRecursively()
            throw IllegalStateException("文件过大或内存不足，无法导入", oom)
        } catch (t: Throwable) {
            bookDir.deleteRecursively()
            throw t
        }
    }

    suspend fun deleteBook(bookId: String) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val updated = _booksFlow.value.filterNot { it.id == bookId }
            persistCatalog(updated)
            File(booksDir, bookId).deleteRecursively()
            File(cacheDir, bookId).deleteRecursively()
        }
    }

    suspend fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        positionMs: Long
    ) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val current = _booksFlow.value
            val target = current.firstOrNull { it.id == bookId } ?: return@withLock
            val clampedIndex = chapterIndex.coerceIn(0, (target.chapters.size - 1).coerceAtLeast(0))
            val updated = current.map { record ->
                if (record.id == bookId) {
                    record.copy(
                        lastChapterIndex = clampedIndex,
                        lastPositionMs = positionMs.coerceAtLeast(0L),
                        lastPlayedAtMs = System.currentTimeMillis()
                    )
                } else {
                    record
                }
            }
            persistCatalog(updated)
        }
    }

    fun getBook(bookId: String): AudiobookRecord? =
        _booksFlow.value.firstOrNull { it.id == bookId }

    fun readChapterParagraphs(bookId: String, chapterIndex: Int): List<String> {
        val book = getBook(bookId) ?: return emptyList()
        val meta = book.chapters.getOrNull(chapterIndex) ?: return emptyList()
        val textFile = File(File(booksDir, bookId), meta.textFileName)
        if (!textFile.exists()) return emptyList()
        return NovelTextCleaner.splitParagraphs(textFile.readText())
    }

    fun chapterCacheDir(bookId: String): File = File(cacheDir, bookId).apply { mkdirs() }

    fun chapterCacheBaseName(chapterIndex: Int, signature: String): String =
        String.format(Locale.US, "ch_%04d_%s", chapterIndex, signature)

    fun isChapterCached(bookId: String, chapterIndex: Int, signature: String): Boolean {
        val dir = File(cacheDir, bookId)
        if (!dir.exists()) return false
        val base = chapterCacheBaseName(chapterIndex, signature)
        val mp3File = File(dir, "$base.mp3")
        val wavFile = File(dir, "$base.wav")
        return (mp3File.exists() && mp3File.length() > 0L) ||
            (wavFile.exists() && wavFile.length() > 0L)
    }

    fun readChapterLrcOrFallback(bookId: String, chapterIndex: Int, signature: String): String {
        val dir = File(cacheDir, bookId)
        val lrcFile = File(dir, "${chapterCacheBaseName(chapterIndex, signature)}.lrc")
        if (lrcFile.exists()) {
            val text = runCatching { lrcFile.readText() }.getOrDefault("")
            if (text.isNotBlank()) return text
        }
        val chapterTitle = getBook(bookId)?.chapters?.getOrNull(chapterIndex)?.title.orEmpty()
        val paragraphs = runCatching { readChapterParagraphs(bookId, chapterIndex) }.getOrDefault(emptyList())
        if (paragraphs.isEmpty()) {
            return if (chapterTitle.isNotBlank()) "[00:00.00]$chapterTitle" else ""
        }
        return buildString {
            var elapsedMs = 0L
            if (chapterTitle.isNotBlank()) {
                append("[00:00.00]").append(chapterTitle).append('\n')
                elapsedMs += 2_000L
            }
            paragraphs.take(120).forEach { para ->
                val mm = (elapsedMs / 60_000L)
                val ss = (elapsedMs % 60_000L) / 1000L
                val cs = (elapsedMs % 1000L) / 10L
                append(String.format(Locale.US, "[%02d:%02d.%02d]%s\n", mm, ss, cs, para))
                elapsedMs += (para.length * 160L).coerceIn(2_000L, 12_000L)
            }
        }
    }

    fun findCachedChapter(
        bookId: String,
        chapterIndex: Int,
        signature: String
    ): SynthesizedAudioChapter? {
        val dir = File(cacheDir, bookId)
        if (!dir.exists()) return null
        val base = chapterCacheBaseName(chapterIndex, signature)
        val mp3File = File(dir, "$base.mp3")
        val wavFile = File(dir, "$base.wav")
        val audioFile = when {
            mp3File.exists() && mp3File.length() > 0L -> mp3File
            wavFile.exists() && wavFile.length() > 0L -> wavFile
            else -> return null
        }
        val mime = if (audioFile.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/mpeg"
        val lrcFile = File(dir, "$base.lrc")
        val lrcText = if (lrcFile.exists()) lrcFile.readText() else ""
        val durationMs = AudioSegmentMerger.probeDurationMs(audioFile)
        return SynthesizedAudioChapter(audioFile, mime, durationMs, lrcText)
    }

    fun saveChapterLrc(bookId: String, chapterIndex: Int, signature: String, lrcText: String) {
        val dir = chapterCacheDir(bookId)
        val lrcFile = File(dir, "${chapterCacheBaseName(chapterIndex, signature)}.lrc")
        lrcFile.writeText(lrcText)
    }

    fun calculateCacheSizeBytes(): Long =
        cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    suspend fun clearAudioCache() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            cacheDir.deleteRecursively()
            cacheDir.mkdirs()
        }
    }

    private fun writeCoverIfPresent(bookDir: File, bytes: ByteArray?, ext: String?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        val safeExt = ext?.lowercase()?.takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        val coverFile = File(bookDir, "cover.$safeExt")
        coverFile.writeBytes(bytes)
        return coverFile.absolutePath
    }

    private fun loadCatalogFromDisk(): List<AudiobookRecord> {
        if (!catalogFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AudiobookRecord>>(catalogFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun persistCatalog(books: List<AudiobookRecord>) {
        val tempFile = File(rootDir, "catalog.json.tmp")
        tempFile.writeText(json.encodeToString(books))
        if (catalogFile.exists()) catalogFile.delete()
        if (!tempFile.renameTo(catalogFile)) {
            tempFile.copyTo(catalogFile, overwrite = true)
            tempFile.delete()
        }
        _booksFlow.value = books
    }
}
