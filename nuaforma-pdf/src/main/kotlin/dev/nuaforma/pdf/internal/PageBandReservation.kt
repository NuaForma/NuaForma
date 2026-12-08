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
             localPage: Int? = null): PdfPage {
        val flow = sequence.flow ?: return sequence.page
        if (flow.bands.none { it.reserveContentSpace }) return sequence.page
        val count = estimate?.sequenceCounts?.get("sequence$index") ?: 1
        val total = estimate?.pages?.size ?: 1
        var top = sequence.page.margins.top
        var bottom = sequence.page.margins.bottom
        val pages = localPage?.let { it..it } ?: (0 until count)
        for (local in pages) {
            PageLayouter.checkCancellation()
            val selected = selected(flow, local, start + local)
            selected.header?.takeIf { it.reserveContentSpace }?.let {
                val content = FlowLayouter.bandContent(it, sequence.page, start + local, total, count, measurer, numbering = sequence.numbering)
                top = maxOf(top, it.offset + content.second)
            }
            selected.footer?.takeIf { it.reserveContentSpace }?.let {
                val content = FlowLayouter.bandContent(it, sequence.page, start + local, total, count, measurer,
                    footer = true, numbering = sequence.numbering)
                bottom = maxOf(bottom, it.offset + content.second)
            }
        }
        if (top + bottom >= sequence.page.height)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Page bands leave no body area")
        return sequence.page.copy(margins = sequence.page.margins.copy(top = top, bottom = bottom))
    }
}
