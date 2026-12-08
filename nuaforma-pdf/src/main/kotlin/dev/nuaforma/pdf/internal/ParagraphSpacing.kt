package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfBlock
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun

internal object ParagraphSpacing {

    fun before(p: PdfParagraph, previousAfter: Float, atStart: Boolean = false, forcedPageStart: Boolean = false): Float {
        val suppressed = atStart && (if (forcedPageStart) p.spacing.suppressBeforeAtForcedPageStart else p.spacing.suppressBeforeAtAreaStart)
        val gap = if (suppressed) 0f else p.spaceBefore
        return if (p.format.collapseSpacing) maxOf(0f, gap - previousAfter) else gap
    }

    fun after(p: PdfParagraph, atCellEnd: Boolean = false): Float =
        if (atCellEnd && p.spacing.suppressAfterAtCellEnd) 0f else p.spaceAfter

    /** Absorb a small rounding difference for an unpainted final table mark within the saved bottom margin. */
    fun finalTableMarkFits(blocks: List<PdfBlock>, index: Int, lineBottom: Float, bodyBottom: Float, nominalBottom: Float): Boolean {
        val overflow = lineBottom - bodyBottom
        if (index != blocks.lastIndex || blocks.getOrNull(index - 1) !is PdfTable ||
            overflow <= .001f || overflow > .25f || lineBottom > nominalBottom + .001f) return false
        val paragraph = blocks[index] as? PdfParagraph ?: return false
        return with(paragraph) {
            !format.pageBreakBefore && !format.keepLines && !format.keepWithNext && format.textDirection == null &&
                pageOffset == null && listLabel == null && contents == null && endDestinations.isEmpty() &&
                borders == null && background == null && lines.isEmpty() && anchoredImages.isEmpty() &&
                runs.all { it is PdfTextRun && it.text.all { character -> character == ' ' } &&
                    it.navigation == null && !it.style.underline && !it.style.strikethrough &&
                    it.style.background == null && it.style.runBorder == null }
        }
    }
}
