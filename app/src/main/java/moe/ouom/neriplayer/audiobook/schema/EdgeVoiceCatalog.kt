package moe.ouom.neriplayer.audiobook.schema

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

data class EdgeVoicePreset(
    val id: String,
    val displayName: String,
    val genderLabel: String,
    val styleDesc: String,
    val locale: String = "zh-CN"
)

object EdgeVoiceCatalog {
    val classicPresets: List<EdgeVoicePreset> = listOf(
        EdgeVoicePreset(
            id = "zh-CN-YunxiNeural",
            displayName = "云希 (Yunxi)",
            genderLabel = "男声",
            styleDesc = "经典阳光叙事，小说演播最常用"
        ),
        EdgeVoicePreset(
            id = "zh-CN-XiaoxiaoNeural",
            displayName = "晓晓 (Xiaoxiao)",
            genderLabel = "女声",
            styleDesc = "经典温暖自然，适合言情/都市/散文"
        ),
        EdgeVoicePreset(
            id = "zh-CN-YunjianNeural",
            displayName = "云健 (Yunjian)",
            genderLabel = "男声",
            styleDesc = "沉稳浑厚有力，适合玄幻/历史/悬疑"
        ),
        EdgeVoicePreset(
            id = "zh-CN-YunyangNeural",
            displayName = "云扬 (Yunyang)",
            genderLabel = "男声",
            styleDesc = "专业播音质感，吐字清晰平稳"
        ),
        EdgeVoicePreset(
            id = "zh-CN-XiaoyiNeural",
            displayName = "晓伊 (Xiaoyi)",
            genderLabel = "女声",
            styleDesc = "清亮灵动轻快，适合轻小说/对话"
        ),
        EdgeVoicePreset(
            id = "zh-CN-YunxiaNeural",
            displayName = "云夏 (Yunxia)",
            genderLabel = "男声",
            styleDesc = "清澈少年声线，适合校园/动漫轻小说"
        ),
        EdgeVoicePreset(
            id = "zh-CN-liaoning-XiaobeiNeural",
            displayName = "晓北 (Xiaobei)",
            genderLabel = "女声",
            styleDesc = "东北方言幽默感，适合轻松喜剧小说"
        ),
        EdgeVoicePreset(
            id = "zh-CN-shaanxi-XiaoniNeural",
            displayName = "晓妮 (Xiaoni)",
            genderLabel = "女声",
            styleDesc = "陕西关中声线，乡土风情鲜明"
        ),
        EdgeVoicePreset(
            id = "zh-HK-HiuMaanNeural",
            displayName = "晓曼 (HiuMaan)",
            genderLabel = "女声",
            styleDesc = "粤语自然女声，适合港风小说",
            locale = "zh-HK"
        ),
        EdgeVoicePreset(
            id = "zh-TW-HsiaoChenNeural",
            displayName = "晓臻 (HsiaoChen)",
            genderLabel = "女声",
            styleDesc = "台湾温柔女声，舒缓细腻",
            locale = "zh-TW"
        )
    )

    fun findPreset(voiceId: String): EdgeVoicePreset =
        classicPresets.firstOrNull { it.id == voiceId } ?: classicPresets.first()
}
