package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PdfWholeCustomBorderRowsTest {
    private val page = PdfPage(280f, 200f, PdfMargins(30f, 30f, 30f, 30f))
    private val style = PdfTextStyle("regular", 10f)
    private val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
    private val outline = PdfBorder(.5f, PdfColor(34, 51, 68))
    private val line = PdfEdgeStroke(outline)
    private val thin = PdfEdgeStroke(PdfBorder(.25f, outline.color))

    private fun paragraph(value: String, height: Float = 15f) =
        PdfParagraph(listOf(PdfTextRun(value, style)), 0f, 0f, format = PdfParagraphFormat(exactLineHeight = height))

    private fun document(narrowBoundary: Int, allowSplit: Boolean, firstPieceFits: Boolean = false,
                         mixedFragment: Boolean = false): PdfDocument {
        val rows = (1..6).map { row ->
            val borders = PdfCellBorders(if (row == narrowBoundary + 1) thin else line, line,
                if (row == narrowBoundary) thin else line, if (row == 3 && mixedFragment) thin else line)
            val text = if (row == 3 && firstPieceFits) listOf(paragraph("R$row", 10f), paragraph("Tail", 10f))
            else listOf(paragraph("R$row"))
            PdfTableRow(listOf(PdfTableCell(text, borders = borders)), allowSplit)
        }
        val table = PdfTable(listOf(130f), rows, cellMargins = PdfMargins(0f, 4f, 0f, 4f), border = outline)
        return PdfDocument(page, listOf(paragraph("Before", if (firstPieceFits) 92f else 103f), table), PdfFlow())
    }

    @Test
    fun `a whole row moves between matching outline strokes for both Word split settings`() {
        for (allow in listOf(true, false)) {
            val pages = DocumentLayouter.plain(document(5, allow), measure, PdfRenderControl()).pages
            assertEquals(listOf(listOf("R1", "R2"), listOf("R3", "R4", "R5", "R6")), pages.map { page ->
                DocumentLayouter.texts(page.elements).map { it.text }.filter { it.startsWith('R') }.toList()
            })
        }
    }

    @Test
    fun `a uniform affected row can split while mixed styles stay in other rows`() {
        val pages = DocumentLayouter.plain(document(5, true, firstPieceFits = true), measure, PdfRenderControl()).pages
        val content = pages.map { DocumentLayouter.texts(it.elements).map { span -> span.text }.toList() }
        assertEquals(listOf("Before", "R1", "R2", "R3"), content[0])
        assertEquals(listOf("Tail", "R4", "R5", "R6"), content[1])
    }

    @Test
    fun `a fitted outline row starts on the next page when its minimum cannot fit`() {
        val thick = PdfEdgeStroke(PdfBorder(3f, outline.color))
        val light = PdfEdgeStroke(PdfBorder(1f, outline.color))
        val header = PdfCellBorders(thick, light, light, light)
        val ordinary = PdfCellBorders(light, light, light, light)
        fun row(value: String, borders: PdfCellBorders = ordinary) =
            PdfTableRow(listOf(PdfTableCell(listOf(paragraph(value)), columnSpan = 2, borders = borders)))
        val long = PdfTableRow(listOf(PdfTableCell((1..3).map { paragraph("Line$it") }, columnSpan = 2, borders = ordinary)),
            allowSplit = true, minimumHeight = 32f)
        val table = PdfTable(listOf(60f, 70f), listOf(row("Header", header), row("One"), row("Two"), long),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null, repeatedHeaderRows = 1,
            preferredWidth = PdfPreferredWidth.points(130f))
        val layout = dev.nuaforma.pdf.internal.TableLayouter.measure(table, measure, 220f)
        fun render(room: Float): List<List<String>> {
            val page = page.copy(height = page.margins.top + layout.offsets[3] + room + page.margins.bottom)
            val pages = DocumentLayouter.plain(PdfDocument(page, listOf(table), PdfFlow()), measure, PdfRenderControl()).pages
            return pages.map { sheet -> DocumentLayouter.texts(sheet.elements).map { it.text }.toList() }
        }

        assertEquals(listOf(listOf("Header", "One", "Two"), listOf("Header", "Line1", "Line2", "Line3")), render(26f))
        assertEquals(listOf(listOf("Header", "One", "Two", "Line1", "Line2"), listOf("Header", "Line3")), render(35f))
    }

    @Test
    fun `a fitted flat grid can split several cells beneath one repeating header`() {
        val thick = PdfEdgeStroke(PdfBorder(3f, outline.color))
        val light = PdfEdgeStroke(PdfBorder(1f, outline.color))
        val heading = PdfCellBorders(light, light, thick, light)
        val ordinary = PdfCellBorders(thick, light, thick, light)
        fun cell(texts: List<String>, borders: PdfCellBorders = ordinary) =
            PdfTableCell(texts.map { paragraph(it) }, borders = borders)
        val header = PdfTableRow(listOf(cell(listOf("Name"), heading), cell(listOf("Value"), heading)))
        val first = PdfTableRow(listOf(cell(listOf("X")), cell(listOf("Y"))))
        val splitting = PdfTableRow(listOf(cell(listOf("L1", "L2", "L3")), cell(listOf("R1", "R2", "R3"))),
            allowSplit = true, minimumHeight = 32f)
        val table = PdfTable(listOf(60f, 70f), listOf(header, first, splitting), border = null, repeatedHeaderRows = 1,
            preferredWidth = PdfPreferredWidth.points(130f), cellMargins = PdfMargins(0f, 0f, 0f, 0f))
        val measured = dev.nuaforma.pdf.internal.TableLayouter.measure(table, measure, 220f)
        val page = page.copy(height = page.margins.top + measured.offsets[2] + 39f + page.margins.bottom)
        val pages = DocumentLayouter.plain(PdfDocument(page, listOf(table), PdfFlow()), measure, PdfRenderControl()).pages

        assertEquals(listOf(listOf("Name", "Value", "X", "Y", "L1", "L2", "R1", "R2"),
            listOf("Name", "Value", "L3", "R3")), pages.map { sheet ->
            DocumentLayouter.texts(sheet.elements).map { it.text }.toList()
        })
    }

    @Test
    fun `a differing continuation stroke or mixed row fragment retains the diagnostic`() {
        for (value in listOf(document(2, true), document(5, true, firstPieceFits = true, mixedFragment = true))) {
            val failure = assertThrows(PdfRenderException::class.java) {
                DocumentLayouter.plain(value, measure, PdfRenderControl())
            }
            assertEquals("Conflicting borders in fragmented rows are not qualified; table row 3 of 6; grid columns=1", failure.message)
        }
    }
}
