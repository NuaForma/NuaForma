package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class PdfTableWidowControlTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f))
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 10f, 2f) }

    @ParameterizedTest
    @CsvSource("2,19,1|2,|12", "3,19,1|23,|123", "3,34,12|3,|123",
        "4,19,1|234,|1234", "4,34,12|34,12|34", "4,49,123|4,12|34")
    fun wordKeepsTwoLinesOnEachSideOfATableSplit(lines: Int, room: Int, ordinary: String, withWidows: String) {
        assertEquals(ordinary.split('|'), tableLinePages(lines, room, false))
        assertEquals(withWidows.split('|'), tableLinePages(lines, room, true))
    }

    private fun tableLinePages(lines: Int, room: Int, widow: Boolean): List<String> {
        val fill = PdfParagraph(listOf(PdfTextRun("FILL", style)), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 160f - room))
        val runs = buildList<PdfInline> {
            for (number in 1..lines) {
                if (number != 1) add(PdfLineBreak(style))
                add(PdfTextRun(number.toString(), style))
            }
        }
        val paragraph = PdfParagraph(runs, spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 14f, widowControl = widow))
        val cell = PdfTableCell(listOf(paragraph), columnSpan = 2)
        val table = PdfTable(listOf(110f, 110f), listOf(PdfTableRow(listOf(cell), allowSplit = true)),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f))
        val document = PdfDocument(page, listOf(fill, table), PdfFlow())
        val pages = DocumentLayouter.plain(document, measurer, PdfRenderControl()).pages
        return pages.map { rendered ->
            rendered.elements.filterIsInstance<PositionedText>()
                .map { it.text.trim() }.filter { it.toIntOrNull() != null }.joinToString("")
        }
    }

    @Test
    fun `locally uniform explicit cell borders survive a row break inside a different table outline`() {
        val ordinary = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        val accent = PdfEdgeStroke(PdfBorder(.75f, PdfColor(40, 80, 130)))
        val uniform = PdfCellBorders(ordinary, ordinary, ordinary, ordinary)
        fun line(text: String) = PdfParagraph(listOf(PdfTextRun(text, style)), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 14f))
        fun row(label: String, borders: PdfCellBorders) = PdfTableRow(List(2) { column ->
            PdfTableCell(listOf(line("$label$column")), borders = borders)
        })
        fun document(firstCellEdges: PdfCellBorders, repeated: Boolean = false, headerBottom: PdfEdgeStroke = ordinary): PdfDocument {
            val split = PdfTableRow(List(2) { column ->
                PdfTableCell((1..16).map { line("ROW${column}_$it") },
                    borders = if (column == 0) firstCellEdges else uniform)
            }, allowSplit = true)
            val table = PdfTable(listOf(110f, 110f), listOf(
                row("FIRST", PdfCellBorders(accent, accent, headerBottom, accent)), split, row("LAST", uniform),
            ), border = null, repeatedHeaderRows = if (repeated) 1 else 0)
            return PdfDocument(page, listOf(table), PdfFlow())
        }
        for (repeated in listOf(false, true)) {
            val laidOut = DocumentLayouter.plain(document(uniform, repeated), measurer, PdfRenderControl()).pages
            assertEquals(2, laidOut.size)
            val allText = laidOut.flatMap { page -> page.elements.filterIsInstance<PositionedText>().map { it.text } }
            assertEquals(32, allText.count { it.startsWith("ROW") })
            assertEquals(if (repeated) 4 else 2, allText.count { it.startsWith("FIRST") })
        }
        val rejected = assertThrows(PdfRenderException::class.java) {
            DocumentLayouter.plain(document(uniform.copy(left = accent)), measurer, PdfRenderControl())
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, rejected.code)
        val mismatchedHeader = assertThrows(PdfRenderException::class.java) {
            DocumentLayouter.plain(document(uniform, repeated = true, headerBottom = accent), measurer, PdfRenderControl())
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, mismatchedHeader.code)
    }
}
