package com.nuvio.app.features.player

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Repairs legacy-encoding damage in embedded subtitle text.
 *
 * Chinese fansub tracks mix encodings: payloads may be GBK/Big5 bytes, or
 * UTF-8 bytes that a decoder already mangled by applying the ASS style's
 * declared GB2312 encoding. Both produce either replacement characters or
 * mojibake CJK. Candidates are scored by how many common Chinese
 * characters they contain; correct text scores high, mojibake scores low.
 */
internal object SubtitleTextRepair {
    // Most frequent Chinese characters; only used as a scoring signal.
    private const val COMMON_CHARS =
        "的一是在不了有和人这中大为上个国我以要他时来用们生到作地于出就分对成会可主发年动同工也能下过子说产种面而方后多定行学法所民得经十三之进着等部度家电力里如水化高自二理起小物现实加量都两体制机当使点从业本去把性好应开它合还因由其些然前外天政四日那社义事平形相全表间样与关各重新线内数正心反你明看原又么利比或但质气第向道命此变条只没结解问意建月公无系军很情者最立代想已通并提直题党程展五果料象员革位入常文总次品式活设及管特件长求老头基资边流路级少图山统接知较将组见计别她手角期根论运农指几九区强放决西被干做必战先回则任取据处队南给色光门即保治北造百规热领七海口东导器压志世金增争济阶油思术极交受联什认六共权收证改清己美再采转更单风切打白教速花带安场身车例真务具万每目至达走积示议声报斗完类八离华名确才科张信马节话米整空元况今集温传土许步群广石记需段研界拉林律叫且究观越织装影算低持音众书布复容儿须际商非验连断深难近矿千周委素技备半办青省列习响约支般史感劳便团往酸历市克何除消构府称太准精值号率族维划选标写存候毛亲快效斯院查江型眼王按格养易置派层片始却专状育厂京识适属圆包火住调满县局照参红细引听该铁价严龙飞"

    private val commonSet: Set<Char> = COMMON_CHARS.toSet()

    /** Higher is more plausible Chinese text. */
    fun score(text: String): Int {
        var score = 0
        for (ch in text) {
            when {
                ch == '\uFFFD' -> score -= 4
                ch in commonSet -> score += 3
                ch in '\u4E00'..'\u9FFF' -> score += 1
                ch.isLetterOrDigit() -> score += 1
            }
        }
        return score
    }

    /**
     * Decodes a subtitle payload whose encoding is unknown. Strict UTF-8
     * wins outright; otherwise the best-scoring of UTF-8/GB18030/Big5.
     */
    fun decodePayload(payload: ByteArray): String {
        strictDecode(payload, Charsets.UTF_8)?.let { return it }
        val candidates = listOfNotNull(
            payload.toString(Charsets.UTF_8),
            runCatching { payload.toString(Charset.forName("GB18030")) }.getOrNull(),
            runCatching { payload.toString(Charset.forName("Big5")) }.getOrNull(),
        )
        return candidates.maxByOrNull { score(it) } ?: payload.toString(Charsets.UTF_8)
    }

    /**
     * Repairs text that was UTF-8 bytes wrongly decoded as GBK (ASS style
     * encoding applied by the decoder): re-encoding as GB18030 and decoding
     * as UTF-8 restores it. Accepted only when it scores clearly better.
     */
    fun repairMojibake(text: String): String {
        if (text.none { it in '\u4E00'..'\u9FFF' }) return text
        val bytes = runCatching {
            Charset.forName("GB18030").encode(text).let { buffer ->
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            }
        }.getOrNull() ?: return text
        val repaired = strictDecode(bytes, Charsets.UTF_8) ?: return text
        return if (score(repaired) > score(text) + 2) repaired else text
    }

    private fun strictDecode(payload: ByteArray, charset: Charset): String? =
        runCatching {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(payload))
                .toString()
        }.getOrNull()
}
