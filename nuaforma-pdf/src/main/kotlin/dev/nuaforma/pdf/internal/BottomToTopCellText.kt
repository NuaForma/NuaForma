package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** A single horizontal line before the PDF writer turns it onto the cell's vertical axis. */
internal class BottomToTopCellText private constructor(
    private val box: PdfTextBox,
    private val elements: List<PositionedElement>,
    private val alignment: PdfAlignment,
) {
    val length: Float get() = box.width

    fun place(left: Float, bottom: Float, availableLength: Float): PositionedBox {
        if (length > availableLength + .001f) overflow("Rotated cell text exceeds its available height", length, availableLength)
        val spare = (availableLength - length).coerceAtLeast(0f)
        val shift = when (alignment) {
            PdfAlignment.CENTER -> spare / 2f
            PdfAlignment.RIGHT -> spare
            else -> 0f
        }
        val top = bottom - shift - length
        return PositionedBox(box, left + (box.height - box.width) / 2f, top + (box.width - box.height) / 2f, elements)
    }

    companion object {
        fun measure(cell: PdfTableCell, contentWidth: Float, measurer: TextMeasurer): BottomToTopCellText? {
            val p = cell.printableBlocks.singleOrNull() as? PdfParagraph
            if (p == null || p.runs.any { it !is PdfTextRun || it.navigation != null } || p.contents != null || p.listLabel != null ||
                p.background != null || p.borders != null || p.lines.isNotEmpty() || p.anchoredImages.isNotEmpty() ||
                p.cellRectangle != null || p.cellPaths.isNotEmpty() ||
                p.endDestinations.isNotEmpty() || p.format.textDirection != null || p.format.alignment == PdfAlignment.JUSTIFY ||
                p.format.leftIndent != 0f || p.format.rightIndent != 0f || p.format.firstLineIndent != 0f ||
                p.format.keepWithNext || p.format.keepLines || p.format.pageBreakBefore || p.spaceBefore != 0f || p.spaceAfter != 0f ||
                cell.verticalAlignment != PdfVerticalAlignment.TOP)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated table cells require one ordinary text paragraph")
            if (p.runs.all { (it as PdfTextRun).text.isBlank() }) return null
            val normalized = p.copy(format = p.format.copy(alignment = PdfAlignment.LEFT))
            val length = maxOf(1f, PageLayouter.unwrappedTextWidth(normalized, measurer))
            val line = FlowLayouter.paragraph(normalized, length + .001f, measurer, owner = p)
            if (line.lines.size != 1)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated table cell text requires a single line")
            val height = line.heights.single()
            if (height > contentWidth + .001f) overflow("Rotated cell line exceeds its available width", height, contentWidth)
            val box = PdfTextBox(0f, 0f, length, height, listOf(p), rotation = -90f, padding = PdfMargins(0f, 0f, 0f, 0f))
            return BottomToTopCellText(box, line.lines.single(), p.format.alignment)
        }

        private fun overflow(message: String, needed: Float, available: Float): Nothing =
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "$message; required=$needed pt; available=$available pt")
    }
}
