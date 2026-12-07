package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.PositionedTableBorder
import dev.nuaforma.pdf.internal.TableLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PdfMergedHorizontalBorderTest {
    private val measure = TextMeasurer { text, _ -> TextMetrics(text.length * 4f, 8f, 2f) }
    private val black = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)), 2L)
    private val blue = PdfEdgeStroke(PdfBorder(.5f, PdfColor(32, 88, 170)), 1L)

    private fun table(top: PdfEdgeStroke = blue, side: PdfEdgeStroke? = null,
        preferredWidth: Float? = null, finalBottom: PdfEdgeStroke? = null): PdfTable {
        val paragraph = PdfParagraph(listOf(PdfTextRun("Cell", PdfTextStyle("regular", 10f))),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val merged = PdfTableCell(listOf(paragraph), columnSpan = 2, borders = PdfCellBorders(bottom = black, left = side))
        val flat = PdfTableCell(listOf(paragraph), borders = PdfCellBorders(top = top, bottom = finalBottom))
        return PdfTable(listOf(80f, 60f), listOf(PdfTableRow(listOf(merged)), PdfTableRow(listOf(flat, flat))),
            border = null, preferredWidth = preferredWidth?.let(PdfPreferredWidth::points))
    }

    @Test
    fun `equal-width horizontal strokes can meet at a merged row`() {
        val measured = TableLayouter.measure(table(), measure, 200f)
        val picture = mutableListOf<dev.nuaforma.pdf.internal.PositionedElement>()
        TableLayouter.slice(measured, 0f, measured.contentEnd, 0f, 0f, picture)
        val strokes = picture.filterIsInstance<PositionedTableBorder>()
        assertTrue(strokes.isNotEmpty())
        assertTrue(strokes.all { it.horizontal })
        assertEquals(setOf(black, blue), strokes.map { it.stroke }.toSet())
    }

    @Test
    fun `a complete merged row outline reserves the winning stroke on both boundaries`() {
        val content = PdfParagraph(listOf(PdfTextRun("Cell", PdfTextStyle("regular", 10f))),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val thicker = PdfEdgeStroke(PdfBorder(1f, black.border.color), 3L)
        val regular = PdfTableCell(listOf(content), borders = PdfCellBorders(blue, blue, blue, blue))
        val merged = PdfTableCell(listOf(content), columnSpan = 2,
            borders = PdfCellBorders(thicker, thicker, thicker, thicker))
        val row = PdfTableRow(listOf(regular, regular))
        val source = PdfTable(listOf(80f, 60f), listOf(row, PdfTableRow(listOf(merged)), row), border = blue.border)

        val measured = TableLayouter.measure(source, measure, 200f)
        assertEquals(listOf(.5f, 1f, 1f), measured.topInsets)
    }

    @Test
    fun `automatic tables retain compatible saved widths at an omitted edge and a shorter full span`() {
        val content = PdfParagraph(listOf(PdfTextRun("Cell", PdfTextStyle("regular", 10f))),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val thicker = PdfEdgeStroke(PdfBorder(1f, blue.border.color), 3L)
        val outline = PdfCellBorders(thicker, thicker, thicker, thicker)
        fun cell(points: Float, span: Int = 1, edges: PdfCellBorders? = null) = PdfTableCell(
            listOf(content), columnSpan = span, preferredWidth = PdfPreferredWidth.points(points), borders = edges)
        fun table(first: PdfTableRow, last: PdfTableRow) = PdfTable(listOf(80f, 60f), listOf(first, last),
            border = blue.border, widthPolicy = PdfTableWidthPolicy.AUTO_FIT)

        val omitted = PdfTableRow(listOf(cell(80f))).withOmittedColumns(0, 1)
        val full = PdfTableRow(listOf(cell(140f, 2)))
        val measured = TableLayouter.measure(table(omitted, full), measure, 200f)
        assertEquals(listOf(80f, 60f), measured.table.columnWidths)
        assertEquals(1, measured.table.rows.first().omittedTrailingColumns)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(omitted, PdfTableRow(listOf(cell(135f, 2)))), measure, 200f)
        }.code)

        val regularEdges = PdfCellBorders(blue, blue, blue, blue)
        val regular = PdfTableRow(listOf(cell(80f, edges = regularEdges), cell(60f, edges = regularEdges)))
        val shorter = PdfTableRow(listOf(cell(80f, 2, outline)))
        val bounded = TableLayouter.measure(table(regular, shorter), measure, 200f)
        assertEquals(listOf(80f, 60f), bounded.table.columnWidths)
        assertEquals(1f, bounded.topInsets.last())
    }

    @Test
    fun `mixed widths and vertical custom sides still require supported merge geometry`() {
        val thick = PdfEdgeStroke(PdfBorder(.75f, blue.border.color), blue.priority)
        for (source in listOf(table(top = thick), table(side = black))) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT,
                assertThrows(PdfRenderException::class.java) { TableLayouter.measure(source, measure, 200f) }.code)
        }
    }

    @Test
    fun `fixed matching widths reserve the winning border at a horizontal span`() {
        val thick = PdfEdgeStroke(PdfBorder(1f, blue.border.color), 1L)
        val measured = TableLayouter.measure(table(top = thick, preferredWidth = 140f), measure, 200f)
        assertEquals(listOf(0f, .5f), measured.topInsets)
        assertTrue(TableLayouter.canFragmentRow(measured, 0))
        assertEquals(.5f, measured.fragmentClosing(0))
        assertFalse(TableLayouter.canContinueBetweenRows(measured, 1))
        assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(top = thick, preferredWidth = 135f), measure, 200f)
        }
    }

    @Test
    fun `a narrow unused slot in a fixed grid leaves the preceding cell outline visible`() {
        val content = PdfParagraph(listOf(PdfTextRun("Cell", PdfTextStyle("regular", 10f))),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val light = PdfEdgeStroke(PdfBorder(1f, blue.border.color), 1L)
        val heavy = PdfEdgeStroke(PdfBorder(3f, blue.border.color), 2L)
        val full = PdfTableRow(listOf(PdfTableCell(listOf(content), columnSpan = 2,
            borders = PdfCellBorders(heavy, light, heavy, light))))
        val shorter = PdfTableRow(listOf(PdfTableCell(listOf(content),
            borders = PdfCellBorders(light, light, light, light)))).withOmittedColumns(0, 1)
        fun source(slot: Float) = PdfTable(listOf(80f, slot), listOf(full, shorter), border = null, repeatedHeaderRows = 1,
            preferredWidth = PdfPreferredWidth.points(80f + slot))

        val layout = TableLayouter.measure(source(1.75f), measure, 200f)
        val elements = mutableListOf<dev.nuaforma.pdf.internal.PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 0f, 0f, elements)
        val vertical = elements.filterIsInstance<PositionedTableBorder>().filterNot { it.horizontal }
        assertTrue(vertical.any { it.x == 81.75f && it.top == 0f })
        assertTrue(vertical.any { it.x == 80f && it.top == layout.offsets[1] })
        assertFalse(vertical.any { it.x == 81.75f && it.top >= layout.offsets[1] })
        assertThrows(PdfRenderException::class.java) { TableLayouter.measure(source(3f), measure, 200f) }

        val paginated = PdfTable(listOf(80f, 1.75f), listOf(full, full, shorter), border = null, repeatedHeaderRows = 1,
            preferredWidth = PdfPreferredWidth.points(81.75f), cellMargins = PdfMargins(0f, 0f, 0f, 0f))
        val measured = TableLayouter.measure(paginated, measure, 160f)
        val firstTwo = measured.offsets[2] + measured.closing
        val page = PdfPage(180f, firstTwo + 21f, PdfMargins(10f, 10f, 10f, 10f))
        val pages = dev.nuaforma.pdf.internal.FlowLayouter.layout(PdfDocument(page, listOf(paginated), PdfFlow()), measure)
        assertEquals(2, pages.size)
        assertEquals(listOf(2, 2), pages.map { sheet -> sheet.elements.count { it is dev.nuaforma.pdf.internal.PositionedText } })
    }

    @Test
    fun `whole rows with fitted horizontal rules can close with their own colors`() {
        val thick = PdfEdgeStroke(PdfBorder(1f, blue.border.color), 1L)
        val measured = TableLayouter.measure(table(top = thick, preferredWidth = 140f, finalBottom = black),
            measure, 200f)
        assertTrue(TableLayouter.canContinueBetweenRows(measured, 1))
        assertFalse(TableLayouter.canContinueBetweenRows(measured, 0))
    }
}
