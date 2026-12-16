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
             localPage: Int? = null, useContinuationMargins: Boolean = localPage != null && localPage > 0): PdfPage {
        val base = sequence.continuationMargins?.takeIf { useContinuationMargins }
            ?.let { sequence.page.copy(margins = it) } ?: sequence.page
        val flow = sequence.flow ?: return base
        if (flow.bands.none { it.reserveContentSpace }) return base
        val count = estimate?.sequenceCounts?.get("sequence$index") ?: 1
        val total = estimate?.pages?.size ?: 1
        var top = base.margins.top
        var bottom = base.margins.bottom
        val pages = localPage?.let { it..it } ?: (0 until count)
        for (local in pages) {
            PageLayouter.checkCancellation()
            val selected = selected(flow, local, start + local)
            selected.header?.takeIf { it.reserveContentSpace }?.let {
                val content = FlowLayouter.bandContent(it, base, start + local, total, count, measurer, numbering = sequence.numbering)
                top = maxOf(top, it.offset + content.second, it.minimumBodyOffset)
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
}
