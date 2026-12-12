package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Physical placement of a frame occupying a single otherwise empty body line. */
internal object InlineTextFrameLayout {
    data class Line(val left: Float, val top: Float, val height: Float)

    fun fit(frame: PdfTextBox, page: PdfPage, measurer: TextMeasurer): PdfTextBox {
        if (frame.autoFit == null) return frame
        val measured = BoxLayouter.layout(frame.withInlineParagraph(null), page, 0f, measurer, inlineBodyNavigation = true).box
        return measured.withInlineParagraph(frame.inlineParagraph, frame.inlinePadding)
    }

    fun measure(frame: PdfTextBox, paragraph: PdfParagraph, page: PdfPage, measurer: TextMeasurer): Line {
        val format = paragraph.format
        val multiple = format.automaticLineSpacing?.multiple ?: 1f
        if (format.exactLineHeight != null || format.textDirection != null || multiple < 1f)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline text frames require automatic or minimum line spacing")
        ParagraphBounds.check(paragraph, page)
        val nominal = paragraph.withMinimumLineHeight(null).copy(
            format = format.copy(automaticLineSpacing = PdfAutomaticLineSpacing(1f)))
        val natural = PageLayouter.automaticBox(nominal, measurer)?.first
            ?: throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline text frame line metrics unavailable")
        val resolved = fit(frame, page, measurer)
        val pad = resolved.inlinePadding
        val inlineHeight = resolved.height + pad.top + pad.bottom
        val advance = maxOf(inlineHeight, natural, paragraph.minimumLineHeight ?: 0f)
        val left = page.margins.left + format.leftIndent + format.firstLineIndent
        val available = page.width - page.margins.right - format.rightIndent - left
        val required = resolved.width + pad.left + pad.right
        val remaining = available - required
        val offset = if (remaining < -.001f) {
            if (!paragraph.inlineFrameMarginOverflow) throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Inline text frame exceeds the line width; required=$required pt; available=$available pt")
            val physical = page.width - left
            if (required > physical + .001f) throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Inline text frame exceeds the page width; required=$required pt; available=$physical pt")
            // Word starts a frame wider than its line at the left text edge, even for centered or right alignment.
            0f
        } else when (format.alignment) {
            // A single frame has no gaps to expand on its line.
            PdfAlignment.LEFT, PdfAlignment.JUSTIFY -> 0f
            PdfAlignment.CENTER -> remaining / 2f
            PdfAlignment.RIGHT -> remaining
        }
        return Line(left + offset + pad.left, advance - resolved.height - pad.bottom, advance + (multiple - 1f) * natural)
    }
}
