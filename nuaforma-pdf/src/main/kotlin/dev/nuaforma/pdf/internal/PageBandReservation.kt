package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Reuses ordinary band measurement before body/footnote pagination; field values converge with page counts. */
internal object PageBandReservation {

    fun selected(flow: PdfFlow, localPage: Int, number: Int): PdfPageBands = when {
        localPage == 0 && flow.firstPageBands != null -> flow.firstPageBands
        number % 2 == 0 && flow.evenPageBands != null -> flow.evenPageBands
        else -> PdfPageBands(flow.header, flow.footer)
    }

    fun page(sequence: PdfPageSequence, index: Int, start: Int, estimate: DocumentLayout?, measurer: TextMeasurer,
             localPage: Int? = null, useContinuationMargins: Boolean = localPage != null && localPage > 0,
             pageMargins: PdfMargins? = null): PdfPage {
        val base = (pageMargins ?: sequence.continuationMargins?.takeIf { useContinuationMargins })
            ?.let { sequence.page.copy(margins = it) } ?: sequence.page
        val flow = sequence.flow ?: return base
        if (sequence.pageBands.none { it.reserveContentSpace }) return base
        val continuationBands = sequence.continuationBands.takeIf { useContinuationMargins }
        val count = estimate?.sequenceCounts?.get("sequence$index") ?: 1
        val total = estimate?.pages?.size ?: 1
        var top = base.margins.top
        var bottom = base.margins.bottom
        val pages = localPage?.let { it..it } ?: (0 until count)
        for (local in pages) {
            PageLayouter.checkCancellation()
            val selected = continuationBands ?: selected(flow, local, start + local)
            selected.header?.takeIf { it.reserveContentSpace }?.let {
                val content = FlowLayouter.bandContent(it, base, start + local, total, count, measurer, numbering = sequence.numbering)
                val bodyTop = maxOf(base.margins.top, it.offset + content.second, it.minimumBodyOffset)
                if (bodyTop < it.sideWrapBottom - .001f) {
                    val clearTop = bodyTop + blankLeadingHeight(sequence, base, measurer, local, it.sideWrapBottom - bodyTop)
                    if (clearTop < it.sideWrapBottom - .001f) {
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Header artwork wraps beside printable body content")
                    }
                }
                top = maxOf(top, bodyTop)
            }
            selected.footer?.takeIf { it.reserveContentSpace }?.let {
                val content = FlowLayouter.bandContent(it, base, start + local, total, count, measurer,
                    footer = true, numbering = sequence.numbering)
                bottom = maxOf(bottom, it.offset + content.second, it.minimumBodyOffset)
            }
        }
        if (top + bottom >= base.height)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Page bands leave no body area")
        return base.copy(margins = base.margins.copy(top = top, bottom = bottom))
    }

    private fun blankLeadingHeight(sequence: PdfPageSequence, page: PdfPage, measurer: TextMeasurer, local: Int,
                                   required: Float): Float {
        if (local != 0 || sequence.bodyColumnRegions.isNotEmpty()) return 0f
        val width = page.width - page.margins.left - page.margins.right
        var height = 0f
        // Blank paragraphs provide at least their line height even with collapsed or suppressed spacing.
        for ((index, block) in sequence.blocks.withIndex()) {
            PageLayouter.checkCancellation()
            val blank = block as? PdfParagraph ?: break
            if (!FlowLayouter.unprintedBandAnchor(blank) || blank.anchoredImages.isNotEmpty() || blank.pageOffset != null ||
                blank.format.pageBreakBefore || blank.format.keepWithNext ||
                (blank.format.exactLineHeight == null && blank.format.automaticLineSpacing == null && blank.minimumLineHeight == null)) break
            val next = sequence.blocks.getOrNull(index + 1) as? PdfParagraph
            height += FlowLayouter.paragraph(blank, width, measurer, next = next, ordinaryBody = true).height()
            if (height >= required - .001f) break
        }
        return height
    }
}
