package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext

/** Split default-hint text between the Latin and unshaped East Asian font slots. */
internal object WordEastAsianFontSelection {
    data class Segment(val text: String, val eastAsian: Boolean)

    private val scripts = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA)

    fun usesEastAsianSlot(point: Int): Boolean = Character.UnicodeScript.of(point) in scripts ||
        point in 0x3000..0x303F || point in 0xFF01..0xFF60 || point == 0x30FC

    fun segments(text: String, remaining: Int, context: GenerationContext, reject: (String) -> Nothing): List<Segment> {
        val result = mutableListOf<Segment>()
        var start = 0
        var offset = 0
        var selected = usesEastAsianSlot(text.codePointAt(0))

        fun emit(end: Int) {
            if (result.size >= remaining) reject("Paragraph font-switch budget exceeded")
            result += Segment(text.substring(start, end), selected)
            start = end
        }

        while (offset < text.length) {
            context.checkActive()
            val point = text.codePointAt(offset)
            val eastAsian = usesEastAsianSlot(point)
            if (point > 0xFFFF || !eastAsian && point !in 0x20..0x7E)
                reject("Only ASCII and ordinary East Asian characters can use separate East Asian fonts")
            if (eastAsian != selected) {
                emit(offset)
                selected = eastAsian
            }
            offset += Character.charCount(point)
        }
        emit(text.length)
        return result
    }
}
