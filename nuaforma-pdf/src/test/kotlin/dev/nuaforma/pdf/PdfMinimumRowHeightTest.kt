package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfMinimumRowHeightTest {
    private val style = PdfTextStyle("regular", 10f)
    private val measure = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }

    private fun paragraph(value: String) = PdfParagraph(listOf(PdfTextRun(value, style)), 0f, 0f,
        PdfParagraphFormat(exactLineHeight = 14f, widowControl = false))

    private fun table(rows: List<PdfTableRow>) = PdfTable(listOf(100f), rows,
        cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)

    @Test
    fun `minimum floors retain natural content and distribute vertical alignment space`() {
        val cells = PdfVerticalAlignment.entries.map { alignment ->
            PdfTableCell(listOf(paragraph(alignment.name)), verticalAlignment = alignment)
        }
        val source = PdfTable(listOf(60f, 60f, 60f), listOf(PdfTableRow(cells, minimumHeight = 40f)),
            cellMargins = PdfMargins(2f, 3f, 4f, 3f), border = null)
        val layout = TableLayouter.measure(source, measure, 180f)
        assertEquals(listOf(40f), layout.heights)
        val painted = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 0f, 0f, painted)
        val positions = painted.filterIsInstance<PositionedText>().associate { it.text to it.baseline }
        assertEquals(10f, positions.getValue("CENTER") - positions.getValue("TOP"), .001f)
        assertEquals(20f, positions.getValue("BOTTOM") - positions.getValue("TOP"), .001f)
        val small = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Natural")))), minimumHeight = 5f)))
        assertEquals(listOf(14f), TableLayouter.measure(small, measure, 100f).heights)
    }

    @Test
    fun `spans nested tables and normalization retain each row floor`() {
        val span = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Span")), rowSpan = 2)), minimumHeight = 20f),
            PdfTableRow(emptyList(), minimumHeight = 30f)))
        assertEquals(listOf(20f, 30f), TableLayouter.measure(span, measure, 100f).heights)
        val inner = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Nested")))), minimumHeight = 45f)))
        val outer = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(inner))), minimumHeight = 100f)))
        val normalized = DocumentTransforms.normalized(PdfDocument(PdfPage(200f, 240f, PdfMargins(20f, 20f, 20f, 20f)), listOf(outer)))
        val copied = normalized.blocks.single() as PdfTable
        assertEquals(100f, copied.rows.single().minimumHeight)
        assertEquals(45f, (copied.rows.single().cells.single().blocks.single() as PdfTable).rows.single().minimumHeight)
        assertEquals(listOf(100f), TableLayouter.measure(copied, measure, 160f).heights)
    }

    @Test
    fun `page-band field reconstruction preserves minimum height`() {
        val field = PdfParagraph(listOf(PdfPageNumber(style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f, widowControl = false))
        val header = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(field))), minimumHeight = 30f)))
        val doc = DocumentTransforms.normalized(PdfDocument(PdfPage(200f, 180f, PdfMargins(60f, 20f, 20f, 20f)),
            listOf(paragraph("Body")), PdfFlow(header = PdfPageBand(5f, 45f, listOf(header)))))
        val pages = FlowLayouter.layout(doc, measure)
        val decorated = FlowLayouter.decorate(pages, requireNotNull(doc.flow), 1, 1, measure)
        assertTrue(decorated.single().elements.filterIsInstance<PositionedRectangle>().any { it.height == 30f })
    }

    @Test
    fun `active floors move intact with repeated headers and impossible floors reject`() {
        val header = PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Header")))), minimumHeight = 15f)
        val row = PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Data")))), allowSplit = true, minimumHeight = 60f)
        val rows = PdfTable(listOf(100f), listOf(header, row), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null, repeatedHeaderRows = 1)
        val first = paragraph("Before").copy(format = PdfParagraphFormat(exactLineHeight = 50f))
        val page = PdfPage(140f, 140f, PdfMargins(20f, 20f, 20f, 20f))
        val layouts = FlowLayouter.layout(PdfDocument(page, listOf(first, rows), PdfFlow()), measure)
        assertEquals(2, layouts.size)
        assertFalse(layouts.first().elements.filterIsInstance<PositionedText>().any { it.text == "Header" })
        assertTrue(layouts.last().elements.filterIsInstance<PositionedRectangle>().any { it.height == 60f })
        val impossible = table(listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Small")))), allowSplit = true, minimumHeight = 101f)))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(impossible), PdfFlow()), measure)
        }.code)
    }

    @Test
    fun `a fixed height survives normalization and refuses to clip text`() {
        val row = PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Fixed")))))
        val exact = table(listOf(row.withExactHeight(40f)))
        val document = PdfDocument(PdfPage(200f, 240f, PdfMargins(20f, 20f, 20f, 20f)), listOf(exact), PdfFlow())
        val normalized = DocumentTransforms.normalized(document).blocks.single() as PdfTable
        assertEquals(40f, normalized.rows.single().exactHeight)
        assertEquals(listOf(40f), TableLayouter.measure(normalized, measure, 160f).heights)
        val failure = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(listOf(row.withExactHeight(8f))), measure, 160f)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        assertTrue(failure.message.orEmpty().contains("required=14.0 pt; available=8.0 pt"))
        assertThrows(IllegalArgumentException::class.java) {
            PdfTableRow(row.cells, allowSplit = true).withExactHeight(20f)
        }
    }

    @Test
    fun `a fixed body row crops a single inline picture without resizing it`() {
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 36f, 90f)
        val picture = PdfParagraph(listOf(PdfImageRun(image)), 0f, 0f,
            PdfParagraphFormat(alignment = PdfAlignment.RIGHT, automaticLineSpacing = PdfAutomaticLineSpacing(1f)))
        val row = PdfTableRow(listOf(PdfTableCell(listOf(picture)))).withExactHeight(60f)
        val layout = TableLayouter.measure(table(listOf(row)), measure, 100f)
        assertEquals(listOf(60f), layout.heights)
        val painted = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 0f, 0f, painted)
        val positioned = painted.filterIsInstance<PositionedImage>().single()
        assertEquals(90f, positioned.image.height)
        assertEquals(64f, positioned.x, .001f)
        assertEquals(60f, requireNotNull(positioned.clip).bottom, .001f)
    }

    @Test
    fun `a fixed body row may shorten only unpainted trailing paragraph spacing`() {
        val content = paragraph("Fixed").copy(spaceAfter = 10f)
        val row = PdfTableRow(listOf(PdfTableCell(listOf(content))))
        val fitted = TableLayouter.measure(table(listOf(row.withExactHeight(15f))), measure, 100f)
        assertEquals(listOf(15f), fitted.heights)
        assertEquals(14f, fitted.rowCells(0).single().pieces.single().height)

        val failure = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(listOf(row.withExactHeight(13f))), measure, 100f)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
    }

    @Test
    fun `an unpainted blank tail does not displace a fitted last line in a fixed row`() {
        val content = paragraph("Fixed")
        val row = PdfTableRow(listOf(PdfTableCell(listOf(content, paragraph(" ")))))
        val fitted = TableLayouter.measure(table(listOf(row.withExactHeight(13.8f))), measure, 100f)
        assertEquals(listOf(13.8f), fitted.heights)
        val piece = fitted.rowCells(0).single().pieces.single()
        assertEquals(13.8f, piece.height)
        assertEquals("Fixed", piece.elements.filterIsInstance<PositionedText>().single().text)

        val failure = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(listOf(row.withExactHeight(12f))), measure, 100f)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
    }

    @Test
    fun `a fixed empty cell with two paragraph marks keeps its saved row height`() {
        val row = PdfTableRow(listOf(PdfTableCell(listOf(paragraph(" "), paragraph(" ")))))
        val fitted = TableLayouter.measure(table(listOf(row.withExactHeight(20f))), measure, 100f)
        assertEquals(listOf(20f), fitted.heights)
        assertTrue(fitted.rowCells(0).single().pieces.isEmpty())
    }

    @Test
    fun `a bottom blank paragraph does not grow either exact row of a merged cell`() {
        val points = PdfMargins(0f, 0f, 0f, 0f)
        fun source(lastHeight: Float): PdfTable {
            val label = listOf(paragraph("First"), paragraph("Second"), paragraph("Third")) + List(5) { paragraph(" ") }
            val first = PdfTableRow(listOf(PdfTableCell(label, rowSpan = 2), PdfTableCell(listOf(paragraph("A")))), minimumHeight = 20f)
            val second = PdfTableRow(listOf(PdfTableCell(listOf(paragraph("B")))))
            return PdfTable(listOf(70f, 30f), listOf(first, second.withExactHeight(lastHeight)),
                cellMargins = points, border = null)
        }
        val fitted = TableLayouter.measure(source(22f), measure, 100f)
        assertEquals(listOf(20f, 22f), fitted.heights)
        val merged = fitted.cells.single { it.placement.cell.rowSpan == 2 }
        assertEquals(listOf("First", "Second", "Third"), merged.pieces.flatMap { it.elements }.filterIsInstance<PositionedText>().map { it.text })
        val failure = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(source(20f), measure, 100f)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
    }

    @Test
    fun `natural content above a small floor retains all fragmented lines`() {
        val row = PdfTableRow(listOf(PdfTableCell((0 until 40).map { paragraph("L${it.toString().padStart(2, '0')}") })),
            allowSplit = true, minimumHeight = 30f)
        val page = PdfPage(140f, 160f, PdfMargins(20f, 20f, 20f, 20f))
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(table(listOf(row))), PdfFlow()), measure)
        assertTrue(pages.size > 1)
        assertEquals(40, pages.flatMap { it.elements }.filterIsInstance<PositionedText>().count { it.text.startsWith("L") })
        for (invalid in listOf(-1f, Float.NaN, Float.POSITIVE_INFINITY, 14_401f)) {
            assertThrows(IllegalArgumentException::class.java) { PdfTableRow(row.cells, minimumHeight = invalid) }
        }
        assertNull(PdfTableRow(row.cells).minimumHeight)
    }

}
