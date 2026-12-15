package moe.ouom.neriplayer.audiobook.parser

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

import moe.ouom.neriplayer.audiobook.schema.NovelFormat

data class ParsedNovelChapter(
    val title: String,
    val content: String
)

data class ParsedNovelBook(
    val title: String,
    val author: String,
    val format: NovelFormat,
    val coverBytes: ByteArray? = null,
    val coverExtension: String? = null,
    val chapters: List<ParsedNovelChapter>
)

class NovelImportException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)
