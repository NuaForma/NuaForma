package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfSingleLineCellPaginationTest {
    private val font = PdfTextStyle("regular", 10f)
    private val page = PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f))
    private val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 10f, 2f) }

    @Test
    fun `keep lines and widow control leave a single line in a spanning cell unchanged`() {
        val runs = listOf(PdfTextRun("CELL", font))
        val baseline = render(runs, keep = false, widow = false)
        assertEquals(baseline, render(runs, keep = true, widow = false))
        assertEquals(baseline, render(runs, keep = false, widow = true))
    }

    @Test
    fun `keep lines is accepted in a spanning cell before the final row when it already fits`() {
        val runs = listOf(PdfTextRun("FIRST", font), PdfLineBreak(font), PdfTextRun("SECOND", font))
        assertEquals(render(runs, keep = false, widow = false, finalRow = false),
            render(runs, keep = true, widow = false, finalRow = false))
    }

    @Test
    fun `fitting cell padding is preserved and overwide padding advances one empty line`() {
        val text = PdfTextRun("CELL", font)
        val fitting = listOf(text.copy(text = "    CELL"))
        assertEquals(render(fitting, keep = false, widow = false),
            render(fitting, keep = false, widow = false, wrapLeadingSpaces = true))
        assertNotEquals(render(listOf(text), keep = false, widow = false),
            render(fitting, keep = false, widow = false, wrapLeadingSpaces = true))

        val paddingFace = PdfTextStyle("italic", 10f)
        val overwide = listOf(PdfTextRun(" ".repeat(44), paddingFace), text)
        assertEquals(render(listOf(PdfLineBreak(paddingFace), text), keep = false, widow = false),
            render(overwide, keep = false, widow = false, wrapLeadingSpaces = true))
        assertThrows(PdfRenderException::class.java) { render(overwide, keep = false, widow = false) }
    }

    private fun render(
        runs: List<PdfInline>,
        keep: Boolean,
        widow: Boolean,
        finalRow: Boolean = true,
        wrapLeadingSpaces: Boolean = false
    ): List<*> {
        val paragraph = PdfParagraph(runs,
            format = PdfParagraphFormat(exactLineHeight = 20f, keepLines = keep, widowControl = widow))
            .withOverwideLeadingSpaceWrapping(wrapLeadingSpaces)
        val cell = PdfTableCell(listOf(paragraph), columnSpan = 2)
        val firstRow = PdfTableRow(listOf(cell))
        val rows = if (finalRow) listOf(firstRow) else listOf(firstRow,
            PdfTableRow(List(2) { PdfTableCell(listOf(PdfParagraph(listOf(PdfTextRun("TAIL", font)),
                format = PdfParagraphFormat(exactLineHeight = 20f)))) }))
        val table = PdfTable(listOf(100f, 100f), rows)
        return DocumentLayouter.plain(PdfDocument(page, listOf(table), PdfFlow()), metrics, PdfRenderControl()).pages
    }
}
