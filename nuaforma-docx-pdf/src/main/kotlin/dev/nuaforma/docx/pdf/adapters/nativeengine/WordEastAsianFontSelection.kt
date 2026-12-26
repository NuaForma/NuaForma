package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext

/** Split default-hint text between the Latin and unshaped East Asian font slots. */
internal object WordEastAsianFontSelection {
    data class Segment(val text: String, val eastAsian: Boolean)

    private val scripts = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA)
    private val combiningMarks = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt())

    private val officeChineseLineHeights = mapOf(
        "STXihei" to 1079f / 1000, "STKaiti" to 1120f / 1000, "KaiTi" to 1f, "PMingLiU" to 1f,
    )
    private val officeChineseNames = mapOf("华文细黑" to "STXihei", "华文楷体" to "STKaiti", "楷体" to "KaiTi", "新細明體" to "PMingLiU")

    fun isQualifiedOfficeChineseFace(family: String?): Boolean = family != null && chineseMetricsFamily(family) in officeChineseLineHeights

    // Word adds 30 percent of the font's natural height to these fonts' automatic line boxes.
    fun officeChineseLeading(family: String, pointSize: Float): Float =
        pointSize * officeChineseLineHeights.getValue(chineseMetricsFamily(family)) * .3f

    // Keep the requested resource name. Only the line metrics are shared by these saved names.
    private fun chineseMetricsFamily(family: String): String = officeChineseNames[family] ?: family

    fun isQualifiedFace(family: String?): Boolean = isGothic(family) || family == "SimSun" ||
        isQualifiedOfficeChineseFace(family)

    fun usesEastAsianSlot(point: Int): Boolean = Character.UnicodeScript.of(point) in scripts ||
        point in 0x3000..0x303F || point in 0xFF01..0xFF60 || point == 0x30FC

    fun isMincho(family: String?) = family in setOf("MS Mincho", "ＭＳ 明朝")

    fun isGothic(family: String?) = family.equals("MS Gothic", ignoreCase = true) || family == "ＭＳ ゴシック"

    fun isJapaneseFace(family: String?) = isGothic(family) || isMincho(family)

    fun isTraditionalMing(family: String?) = family in setOf("PMingLiU", "新細明體")

    fun isTraditionalChinese(language: String?) = language == "zh-TW" || language == "zh-HK"

    fun usesJapaneseFrameSlot(point: Int) = usesEastAsianSlot(point) || point == 0x203B || point == 0x25CB || point == 0x30FB

    fun supportsJapaneseFrameText(text: String): Boolean =
        text.isNotEmpty() && text.codePoints().allMatch { it in 0x20..0x7E || usesJapaneseFrameSlot(it) }

    fun supportsUnpositionedJapaneseText(text: String): Boolean = text.all { character ->
        usesJapaneseFrameSlot(character.code) && Character.getType(character) !in combiningMarks
    }

    private val openingPunctuation = "（［｛〈《「『【〔〖〘〚"
    private val closingPunctuation = "、。，．）］｝〉》」』】〕〗〙〛"

    fun usesPairPunctuation(text: String): Boolean = text.any { it in openingPunctuation || it in closingPunctuation }

    fun requiresContextualPunctuationKerning(text: String, sameSideSupported: Boolean): Boolean = (1 until text.length).any { index ->
        val left = text[index - 1]
        val right = text[index]
        left in closingPunctuation && right in openingPunctuation ||
            !sameSideSupported && (left in closingPunctuation && right in closingPunctuation ||
                left in openingPunctuation && right in openingPunctuation)
    }

    fun isMingPunctuation(point: Int): Boolean = point == 0x2014 || point == 0x2026

    fun isFrameQuote(point: Int): Boolean = point == 0x201C || point == 0x201D

    fun segments(text: String, remaining: Int, context: GenerationContext, reject: (String) -> Nothing,
                 simSunFrameQuotes: Boolean = false, latinQuotes: Boolean = false,
                 latinCellEllipsis: Boolean = false, japaneseFrame: Boolean = false,
                 traditionalMingPunctuation: Boolean = false, hintedMingPunctuation: Boolean = false,
                 hintedMinchoHorizontalBar: Boolean = false): List<Segment> {
        fun eastAsian(point: Int) = usesEastAsianSlot(point) || simSunFrameQuotes && isFrameQuote(point) ||
            japaneseFrame && usesJapaneseFrameSlot(point) || hintedMingPunctuation && isMingPunctuation(point) ||
            hintedMinchoHorizontalBar && point == 0x2015
        val result = mutableListOf<Segment>()
        var start = 0
        var offset = 0
        var selected = eastAsian(text.codePointAt(0))

        fun emit(end: Int) {
            if (result.size >= remaining) reject("Paragraph font-switch budget exceeded")
            result += Segment(text.substring(start, end), selected)
            start = end
        }

        while (offset < text.length) {
            context.checkActive()
            val point = text.codePointAt(offset)
            val asian = eastAsian(point)
            if (point > 0xFFFF || !asian && point !in 0x20..0x7E &&
                !(latinQuotes && isFrameQuote(point)) && !(latinCellEllipsis && point == 0x2026) &&
                !(traditionalMingPunctuation && isMingPunctuation(point)))
                reject("Only ASCII and ordinary East Asian characters can use separate East Asian fonts")
            if (asian != selected) {
                emit(offset)
                selected = asian
            }
            offset += Character.charCount(point)
        }
        emit(text.length)
        return result
    }
}
