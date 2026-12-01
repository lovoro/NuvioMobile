package com.nuvio.app.features.player

import com.github.houbb.opencc4j.util.ZhConverterUtil

/**
 * Converts only the embedded target-language subtitle track to Simplified Chinese.
 * Simplified tracks pass through untouched; only a Traditional target track is converted.
 *
 * Whether a track is Traditional is a whole-track property, so callers that
 * accumulate cues should decide once per track with [resolveTraditionalTrack]
 * (metadata first, then a character-evidence vote over many cues) instead of
 * judging every cue in isolation: the per-cue fallback in [isTraditionalTrack]
 * misses Traditional cues that happen to contain no Traditional-only
 * character, which left some merged cues unconverted.
 */
internal object OpenCcSubtitleTextConverter {
    // Characters that only occur in Traditional text (their Simplified forms
    // are different codepoints), and the mirror set that only occurs in
    // Simplified text. Used as voting evidence for whole-track decisions.
    private val TRADITIONAL_ONLY: Set<Char> =
        ("體臺灣國門後發現為這麼裏與說話時間來對於還從進開關學習點線電視網絡廣東萬歲書車馬風雲龍愛歡樂醫藥頭髮" +
            "個們會將樣過實當讓長應邊鄉縣區黨員軍師場報紙條華術義辦處聲這裡歷鐘麼").toSet()
    private val SIMPLIFIED_ONLY: Set<Char> =
        ("体台湾国门后发现为这么里与说话时间来对于还从进开关学习点线电视网络广东万岁书车马风云龙爱欢乐医药头发" +
            "个们会将样过实当让长应边乡县区党员军师场报纸条华术义办处声这里历钟么").toSet()

    /** Unconditional Traditional -> Simplified conversion; safe on already-Simplified text. */
    fun toSimplified(text: String): String {
        if (text.isBlank()) return text
        return runCatching { ZhConverterUtil.toSimple(text) }.getOrElse { text }
    }

    fun toSimplifiedIfTraditional(
        text: String,
        trackLanguage: String?,
        trackLabel: String?,
    ): String {
        if (text.isBlank() || !containsChinese(text)) return text
        if (!isTraditionalTrack(text, trackLanguage, trackLabel)) return text
        return toSimplified(text)
    }

    /** Prefer explicit script/region metadata, then use Traditional-specific characters if metadata is generic. */
    fun isTraditionalTrack(text: String, trackLanguage: String?, trackLabel: String?): Boolean {
        metadataDecision(trackLanguage, trackLabel)?.let { return it }
        return text.any { it in TRADITIONAL_ONLY }
    }

    /**
     * Decides once for a whole track. Returns null while the samples carry no
     * script evidence either way, so callers can keep sampling instead of
     * locking in a guess.
     */
    fun resolveTraditionalTrack(
        samples: List<String>,
        trackLanguage: String?,
        trackLabel: String?,
    ): Boolean? {
        metadataDecision(trackLanguage, trackLabel)?.let { return it }
        var traditionalCount = 0
        var simplifiedCount = 0
        samples.forEach { sample ->
            sample.forEach { char ->
                if (char in TRADITIONAL_ONLY) traditionalCount++
                else if (char in SIMPLIFIED_ONLY) simplifiedCount++
            }
        }
        if (traditionalCount == 0 && simplifiedCount == 0) return null
        if (traditionalCount == simplifiedCount) return null
        return traditionalCount > simplifiedCount
    }

    /** Explicit script/region metadata verdict, or null when metadata is generic or absent. */
    private fun metadataDecision(trackLanguage: String?, trackLabel: String?): Boolean? {
        val metadata = listOfNotNull(trackLanguage, trackLabel)
            .joinToString(" ").trim().lowercase().replace('_', '-')
        if (metadata.isEmpty()) return null
        val explicitTraditional =
            Regex("""(^|[^a-z])(hant|tw|hk|mo|traditional)([^a-z]|$)""").containsMatchIn(metadata) ||
            listOf("繁體", "繁体", "台灣", "台湾", "香港", "澳門", "澳门", "臺灣", "正體")
                .any(metadata::contains)
        if (explicitTraditional) return true
        if (Regex("""(^|[^a-z])(hans|cn|sg|simplified)([^a-z]|$)""").containsMatchIn(metadata) ||
            listOf("简体", "簡體", "中国大陆", "新加坡").any(metadata::contains)
        ) return false
        return null
    }

    private fun containsChinese(text: String): Boolean =
        text.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
}
