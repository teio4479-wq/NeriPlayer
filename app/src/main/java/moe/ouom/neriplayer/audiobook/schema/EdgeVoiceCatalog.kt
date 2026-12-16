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

enum class EdgeVoiceCategory(val label: String) {
    STORYTELLING("经典说书演播"),
    MULTILINGUAL_HD("拟真大模型高清"),
    CLASSIC_CN("经典方言与常规")
}

data class EdgeVoicePreset(
    val presetId: String,
    val id: String,
    val displayName: String,
    val genderLabel: String,
    val styleDesc: String,
    val category: EdgeVoiceCategory = EdgeVoiceCategory.CLASSIC_CN,
    val locale: String = "zh-CN",
    val pitchOffsetHz: Int = 0,
    val rateOffsetPercent: Int = 0,
    val paragraphPauseMs: Int = 360
)

object EdgeVoiceCatalog {
    val classicPresets: List<EdgeVoicePreset> = listOf(
        EdgeVoicePreset(
            presetId = "story_yunjian",
            id = "zh-CN-YunjianNeural",
            displayName = "云健 · 评书先生",
            genderLabel = "男声 · 说书",
            styleDesc = "低沉浑厚、留白从容，适合武侠/历史/悬疑评书",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-CN",
            pitchOffsetHz = -10,
            rateOffsetPercent = -6,
            paragraphPauseMs = 480
        ),
        EdgeVoicePreset(
            presetId = "story_yunyang",
            id = "zh-CN-YunyangNeural",
            displayName = "云扬 · 沉稳播讲",
            genderLabel = "男声 · 演播",
            styleDesc = "专业广播腔调，句末微顿，适合纪实/科幻/权谋",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-CN",
            pitchOffsetHz = -12,
            rateOffsetPercent = -6,
            paragraphPauseMs = 432
        ),
        EdgeVoicePreset(
            presetId = "story_yunjhe",
            id = "zh-TW-YunJheNeural",
            displayName = "云哲 · 古风说书",
            genderLabel = "男声 · 古风",
            styleDesc = "温润书卷气带轻微气口，适合仙侠/古典/散文",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-TW",
            pitchOffsetHz = -8,
            rateOffsetPercent = -4,
            paragraphPauseMs = 432
        ),
        EdgeVoicePreset(
            presetId = "story_wanlung",
            id = "zh-HK-WanLungNeural",
            displayName = "云龙 · 港风粤语说书",
            genderLabel = "男声 · 粤语",
            styleDesc = "地道粤语讲古腔调，适合江湖/港风/都市奇谭",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-HK",
            pitchOffsetHz = -6,
            rateOffsetPercent = -4,
            paragraphPauseMs = 432
        ),
        EdgeVoicePreset(
            presetId = "story_yunxi",
            id = "zh-CN-YunxiNeural",
            displayName = "云希 · 深夜长篇",
            genderLabel = "男声 · 叙事",
            styleDesc = "略降语速与音高，去机械感更适合长篇都市",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-CN",
            pitchOffsetHz = -6,
            rateOffsetPercent = -5,
            paragraphPauseMs = 384
        ),
        EdgeVoicePreset(
            presetId = "story_xiaoxiao",
            id = "zh-CN-XiaoxiaoNeural",
            displayName = "晓晓 · 温润夜读",
            genderLabel = "女声 · 演播",
            styleDesc = "温暖呼吸感强，适合言情/治愈/夜间伴读",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-CN",
            pitchOffsetHz = -4,
            rateOffsetPercent = -4,
            paragraphPauseMs = 408
        ),
        EdgeVoicePreset(
            presetId = "story_hiumaan",
            id = "zh-HK-HiuMaanNeural",
            displayName = "晓曼 · 粤语剧场",
            genderLabel = "女声 · 粤语",
            styleDesc = "细腻粤语广播女声，叙事松弛自然",
            category = EdgeVoiceCategory.STORYTELLING,
            locale = "zh-HK",
            pitchOffsetHz = -2,
            rateOffsetPercent = -3,
            paragraphPauseMs = 384
        ),
        EdgeVoicePreset(
            presetId = "hd_brian",
            id = "en-US-BrianMultilingualNeural",
            displayName = "Brian · 拟真醇厚男声",
            genderLabel = "男声 · HD多语",
            styleDesc = "新一代多语大模型声线，中英文混读几乎无AI感",
            category = EdgeVoiceCategory.MULTILINGUAL_HD,
            locale = "zh-CN",
            pitchOffsetHz = -6,
            rateOffsetPercent = -4,
            paragraphPauseMs = 384
        ),
        EdgeVoicePreset(
            presetId = "hd_andrew",
            id = "en-US-AndrewMultilingualNeural",
            displayName = "Andrew · 松弛叙事男声",
            genderLabel = "男声 · HD多语",
            styleDesc = "播客级自然连贯语调，长听不累耳",
            category = EdgeVoiceCategory.MULTILINGUAL_HD,
            locale = "zh-CN",
            pitchOffsetHz = -4,
            rateOffsetPercent = -3,
            paragraphPauseMs = 360
        ),
        EdgeVoicePreset(
            presetId = "hd_emma",
            id = "en-US-EmmaMultilingualNeural",
            displayName = "Emma · 知性轻声女声",
            genderLabel = "女声 · HD多语",
            styleDesc = "大模型自然咬字与轻重音变化，适合现代小说",
            category = EdgeVoiceCategory.MULTILINGUAL_HD,
            locale = "zh-CN",
            pitchOffsetHz = -2,
            rateOffsetPercent = -3,
            paragraphPauseMs = 384
        ),
        EdgeVoicePreset(
            presetId = "hd_ava",
            id = "en-US-AvaMultilingualNeural",
            displayName = "Ava · 清晰叙事女声",
            genderLabel = "女声 · HD多语",
            styleDesc = "语气舒展富有故事感，双语台词无缝切换",
            category = EdgeVoiceCategory.MULTILINGUAL_HD,
            locale = "zh-CN",
            pitchOffsetHz = 0,
            rateOffsetPercent = -2,
            paragraphPauseMs = 360
        ),
        EdgeVoicePreset(
            presetId = "classic_yunxia",
            id = "zh-CN-YunxiaNeural",
            displayName = "云夏 · 清澈少年",
            genderLabel = "男声 · 轻小说",
            styleDesc = "清亮少年声线，适合校园/动漫轻小说",
            category = EdgeVoiceCategory.CLASSIC_CN,
            locale = "zh-CN",
            paragraphPauseMs = 312
        ),
        EdgeVoicePreset(
            presetId = "classic_xiaoyi",
            id = "zh-CN-XiaoyiNeural",
            displayName = "晓伊 · 灵动轻快",
            genderLabel = "女声 · 对话",
            styleDesc = "清亮灵动，适合轻小说与明快对话",
            category = EdgeVoiceCategory.CLASSIC_CN,
            locale = "zh-CN",
            paragraphPauseMs = 312
        ),
        EdgeVoicePreset(
            presetId = "classic_xiaobei",
            id = "zh-CN-liaoning-XiaobeiNeural",
            displayName = "晓北 · 东北风味",
            genderLabel = "女声 · 方言",
            styleDesc = "东北幽默说书腔，适合轻松喜剧小说",
            category = EdgeVoiceCategory.CLASSIC_CN,
            locale = "zh-CN",
            paragraphPauseMs = 336
        ),
        EdgeVoicePreset(
            presetId = "classic_xiaoni",
            id = "zh-CN-shaanxi-XiaoniNeural",
            displayName = "晓妮 · 陕西方言",
            genderLabel = "女声 · 方言",
            styleDesc = "关中乡土韵味，人物对话鲜明立体",
            category = EdgeVoiceCategory.CLASSIC_CN,
            locale = "zh-CN",
            paragraphPauseMs = 336
        ),
        EdgeVoicePreset(
            presetId = "classic_hsiaochen",
            id = "zh-TW-HsiaoChenNeural",
            displayName = "晓臻 · 台湾舒缓",
            genderLabel = "女声 · 舒缓",
            styleDesc = "温柔细腻的台湾普通话女声",
            category = EdgeVoiceCategory.CLASSIC_CN,
            locale = "zh-TW",
            paragraphPauseMs = 360
        )
    )

    fun presetsByCategory(category: EdgeVoiceCategory): List<EdgeVoicePreset> =
        classicPresets.filter { it.category == category }

    fun findPreset(voiceId: String): EdgeVoicePreset =
        classicPresets.firstOrNull { it.presetId == voiceId || it.id == voiceId }
            ?: classicPresets.first()

    fun findByPresetOrVoiceId(presetId: String?, voiceId: String): EdgeVoicePreset {
        val byPreset = if (!presetId.isNullOrBlank()) {
            classicPresets.firstOrNull { it.presetId == presetId }
        } else {
            null
        }
        if (byPreset != null && (voiceId.isBlank() || byPreset.id == voiceId)) {
            return byPreset
        }
        return classicPresets.firstOrNull { it.id == voiceId }
            ?: byPreset
            ?: classicPresets.first()
    }
}
