package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*
import java.text.Bidi

internal data class LogicalTextSlice(val text: String, val style: PdfTextStyle, val sourceStart: Int)
internal data class VisualTextRun(val text: String, val style: PdfTextStyle, val sourceStart: Int = 0)

/** Resolve each physical line using its complete paragraph context, retaining font/style boundaries. */
internal object BidiLine {
    private data class Token(val text: String, val slice: Int, val level: Byte, val sourceStart: Int)

    fun supportsEmbeddedLatinLetter(points: IntArray): Boolean {
        val index = points.indices.singleOrNull { Character.getDirectionality(points[it]) == Character.DIRECTIONALITY_LEFT_TO_RIGHT }
            ?: return false
        val letter = points[index]
        if (letter !in 'A'.code..'Z'.code && letter !in 'a'.code..'z'.code) return false
        fun separates(point: Int) = point == ' '.code || point in 0x05D0..0x05EA
        if (index == 0 || index == points.lastIndex || !separates(points[index - 1]) || !separates(points[index + 1])) return false
        return points.indices.any { it < index && points[it] in 0x05D0..0x05EA } &&
            points.indices.any { it > index && points[it] in 0x05D0..0x05EA }
    }

    fun visualRuns(paragraph: Bidi, slices: List<LogicalTextSlice>, measurer: TextMeasurer? = null): List<VisualTextRun> {
        val start = slices.first().sourceStart
        val end = slices.last().let { it.sourceStart + it.text.length }
        val line = paragraph.createLineBidi(start, end)
        val tokens = mutableListOf<Token>()
        for ((index, slice) in slices.withIndex()) {
            var offset = 0
            while (offset < slice.text.length) {
                PageLayouter.checkCancellation()
                val point = slice.text.codePointAt(offset)
                val length = Character.charCount(point)
                val level = line.getLevelAt(slice.sourceStart + offset - start).toByte()
                val original = slice.text.substring(offset, offset + length)
                val visual = if (level.toInt() and 1 != 0 && Character.isMirrored(point)) {
                    val paired = when (original) {
                        "(" -> ")"
                        ")" -> "("
                        "[" -> "]"
                        "]" -> "["
                        else -> null
                    }
                    // Mirroring must preserve advances already used when wrapping the paragraph.
                    if (paired == null || measurer == null ||
                        measurer.measure(original, slice.style).width != measurer.measure(paired, slice.style).width)
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Mirrored punctuation is outside the qualified bidi profile")
                    paired
                } else original
                tokens += Token(visual, index, level, slice.sourceStart + offset)
                offset += length
            }
        }
        val visual = tokens.toTypedArray()
        Bidi.reorderVisually(tokens.map { it.level }.toByteArray(), 0, visual, 0, visual.size)
        val result = mutableListOf<VisualTextRun>()
        var slice = -1
        val text = StringBuilder()
        var sourceStart = Int.MAX_VALUE
        fun flush() {
            if (slice >= 0) result += VisualTextRun(text.toString(), slices[slice].style, sourceStart)
            text.setLength(0)
            sourceStart = Int.MAX_VALUE
        }
        for (token in visual) {
            if (token.slice != slice) { flush(); slice = token.slice }
            text.append(token.text)
            sourceStart = minOf(sourceStart, token.sourceStart)
        }
        flush()
        return result
    }
}
