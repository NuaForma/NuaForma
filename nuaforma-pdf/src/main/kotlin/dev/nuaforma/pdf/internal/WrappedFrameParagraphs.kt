package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfBlock
import dev.nuaforma.pdf.PdfPageBreak
import dev.nuaforma.pdf.PdfParagraph

internal object WrappedFrameParagraphs {
    fun firstClearPosition(exclusions: List<Pair<Float, Float>>, from: Float, height: Float): Float {
        var top = from
        while (true) {
            val overlap = exclusions.firstOrNull { (start, end) -> top < end - .001f && top + height > start + .001f }
                ?: return top
            top = overlap.second
        }
    }

    fun lastIfFits(blocks: List<PdfBlock>, first: Int, start: Float, priorSpacing: Float,
                   pageTop: Float, pageBottom: Float, exclusions: List<Pair<Float, Float>>,
                   measure: (Int) -> FlowLayouter.MeasuredParagraph): Int? {
        var top = start
        var previousAfter = priorSpacing
        for (index in first until blocks.size) {
            PageLayouter.checkCancellation()
            val paragraph = blocks[index] as? PdfParagraph ?: return null
            if (index - first >= 32 || paragraph.format.pageBreakBefore || paragraph.anchoredImages.isNotEmpty() ||
                paragraph.runs.any { it is PdfPageBreak }) return null
            val layout = measure(index)
            top += ParagraphSpacing.before(paragraph, previousAfter, top <= pageTop + .001f)
            if (layout.breakAfter.isNotEmpty()) return null
            val heights = if (paragraph.format.keepLines) listOf(layout.height()) else layout.heights
            for (height in heights) {
                top = firstClearPosition(exclusions, top, height) + height
                if (top > pageBottom + .001f) return null
            }
            previousAfter = paragraph.spaceAfter
            top += previousAfter
            if (!paragraph.format.keepWithNext || index == blocks.lastIndex) return index
        }
        return null
    }
}
