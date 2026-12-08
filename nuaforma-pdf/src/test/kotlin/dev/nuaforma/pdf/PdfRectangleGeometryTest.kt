package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.PositionedElement
import dev.nuaforma.pdf.internal.PositionedRectangle
import dev.nuaforma.pdf.internal.TableLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PdfRectangleGeometryTest {
    private val ink = PdfColor(0, 0, 0)
    private val cell = PdfCellRectangle(-5f, 4f, 18f, 14f, ink, null)
    private val inline = PdfRectangleRun(18f, 14f, PdfBorder(1f, ink), PdfMargins(1f, 2f, 3f, 4f))

    @Test
    fun `inline rectangle advance includes every side of its clearance`() {
        assertEquals(24f, inline.advanceWidth)
        assertEquals(18f, inline.advanceHeight)
        assertEquals(1_000f, inline.copy(width = 994f).advanceWidth)
        assertEquals(1_000f, inline.copy(height = 996f).advanceHeight)
        for (invalid in listOf(
            { inline.copy(width = Float.NaN) }, { inline.copy(height = Float.POSITIVE_INFINITY) },
            { inline.copy(width = .09f) }, { inline.copy(height = .09f) },
            { inline.copy(width = 994.01f) }, { inline.copy(height = 996.01f) },
        )) {
            assertEquals("Invalid inline rectangle size",
                assertThrows(IllegalArgumentException::class.java) { invalid() }.message)
        }
    }

    @Test
    fun `cell rectangles require bounded coordinates and visible paint`() {
        assertEquals(-14_400f, cell.copy(left = -14_400f).left)
        assertEquals(14_400f, cell.copy(top = 14_400f).top)
        val border = PdfBorder(1f, ink)
        assertEquals(border, cell.copy(fill = null, border = border).border)
        for (invalid in listOf(
            { cell.copy(left = Float.NaN) }, { cell.copy(left = -14_401f) }, { cell.copy(left = 14_401f) },
            { cell.copy(top = Float.NaN) }, { cell.copy(top = -.01f) }, { cell.copy(top = 14_401f) },
            { cell.copy(width = Float.NaN) }, { cell.copy(width = .09f) }, { cell.copy(width = 1_000.01f) },
            { cell.copy(height = Float.NaN) }, { cell.copy(height = .09f) }, { cell.copy(height = 1_000.01f) },
            { cell.copy(fill = null) },
        )) {
            assertEquals("Invalid table-cell rectangle",
                assertThrows(IllegalArgumentException::class.java) { invalid() }.message)
        }
    }

    @Test
    fun `table layout keeps a cell rectangle at its text anchor and reports conflicts in context`() {
        val style = PdfTextStyle("regular", 10f)
        val paragraph = PdfParagraph(listOf(PdfTextRun("Cell", style)),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val rectangle = PdfCellRectangle(12f, 4f, 18f, 14f, ink, PdfBorder(1f, ink))
        val pictured = paragraph.withCellRectangle(rectangle)
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        fun measure(content: List<PdfBlock> = listOf(pictured), columns: Int = 1, rows: Int = 1,
            split: Boolean = false, alignment: PdfVerticalAlignment = PdfVerticalAlignment.TOP,
            band: Boolean = false, depth: Int = 0): TableLayouter.Measured {
            val cell = PdfTableCell(content, columnSpan = columns, rowSpan = rows, verticalAlignment = alignment)
            val grid = PdfTable(List(columns) { 90f }, listOf(PdfTableRow(listOf(cell), allowSplit = split)) +
                List(rows - 1) { PdfTableRow(emptyList()) })
            return TableLayouter.measure(grid, measurer, 200f, band = band, depth = depth)
        }
        val measured = measure()
        val output = mutableListOf<PositionedElement>()
        TableLayouter.slice(measured, 0f, measured.contentEnd, 20f, 30f, output)
        val box = output.filterIsInstance<PositionedRectangle>().single { it.fill == ink }
        assertEquals(18f, box.width)
        assertEquals(14f, box.height)
        assertEquals(ink, box.fill)
        val unsupported = listOf<() -> Unit>(
            { measure(columns = 2) },
            { measure(rows = 2) },
            { measure(split = true) },
            { measure(alignment = PdfVerticalAlignment.CENTER) },
            { measure(band = true) },
            { measure(depth = 1) },
            { measure(content = listOf(pictured, pictured)) },
            { measure(content = listOf(pictured.withBackground(ink))) },
            { measure(content = listOf(pictured.copy(lines = listOf(PdfLineDrawing(0f, 0f, 10f, 0f))))) },
            { measure(content = listOf(pictured.copy(format = pictured.format.copy(rightIndent = 3f))
                .withPageOffset(PdfParagraphPageOffset(3f, PdfPageSide.EVEN)))) },
            { measure(content = listOf(pictured.copy(borders = PdfParagraphBorders()))) },
        )
        for (invalid in unsupported) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { invalid() }.code)
        }
        for (bounds in listOf(rectangle.copy(top = 0f), rectangle.copy(left = 85f))) {
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
                measure(content = listOf(paragraph.withCellRectangle(bounds)))
            }.code)
        }
    }
}
