package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BottomToTopCellTextTest {
    private val style = PdfTextStyle("fixture", 10f)
    private val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
    private val format = PdfParagraphFormat(exactLineHeight = 10f)
    private val paragraph = PdfParagraph(listOf(PdfTextRun("Text", style)), spaceAfter = 0f, format = format)
    private val ink = PdfColor(0, 0, 0)

    @Test
    fun `centered rotated text moves half of the spare distance`() {
        val placed = listOf(PdfAlignment.LEFT, PdfAlignment.CENTER, PdfAlignment.RIGHT).map { alignment ->
            val cell = cell(paragraph.copy(format = format.copy(alignment = alignment)))
            val measured = requireNotNull(BottomToTopCellText.measure(cell, 20f, metrics))
            assertEquals(20f, measured.length)
            measured.place(5f, 100f, 60f)
        }
        assertEquals(20f, placed[0].top - placed[1].top, .001f)
        assertEquals(20f, placed[1].top - placed[2].top, .001f)
        assertTrue(placed.all { it.box.rotation == -90f })
        assertNull(BottomToTopCellText.measure(cell(paragraph.copy(runs = listOf(PdfTextRun(" ", style)))), 20f, metrics))
    }

    @Test
    fun `rotated cell overflow reports the dimension that does not fit`() {
        val ordinary = cell(paragraph)
        val measured = requireNotNull(BottomToTopCellText.measure(ordinary, 20f, metrics))
        val length = assertThrows(PdfRenderException::class.java) { measured.place(5f, 100f, 19f) }
        assertTrue(length.message.orEmpty().contains("exceeds its available height; required=20.0 pt; available=19.0 pt"))
        val width = assertThrows(PdfRenderException::class.java) { BottomToTopCellText.measure(ordinary, 5f, metrics) }
        assertTrue(width.message.orEmpty().contains("exceeds its available width; required="))
        assertTrue(width.message.orEmpty().endsWith("available=5.0 pt"))
    }

    @Test
    fun `rotated cells reject blocks and paragraph features that cannot be laid out as one text line`() {
        val contents = PdfContents(listOf(PdfContentsLevel(0, style, PdfParagraphFormat())))
        val formats = listOf(
            PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY),
            PdfParagraphFormat(textDirection = PdfTextDirection.RIGHT_TO_LEFT),
            PdfParagraphFormat(leftIndent = 2f),
            PdfParagraphFormat(rightIndent = 2f),
            PdfParagraphFormat(firstLineIndent = 2f),
            PdfParagraphFormat(keepWithNext = true),
            PdfParagraphFormat(keepLines = true),
            PdfParagraphFormat(pageBreakBefore = true),
        )
        val incompatible = formats.map { paragraph.copy(format = it) } + listOf(
            paragraph.copy(runs = listOf(PdfLineBreak(style))),
            paragraph.copy(runs = listOf(PdfTextRun("Link", style, PdfTextNavigation(link = PdfLink.Internal("anchor"))))),
            paragraph.copy(runs = listOf(PdfTextRun(" ", style)), contents = contents),
            paragraph.withBackground(ink),
            paragraph.copy(borders = PdfParagraphBorders(top = PdfParagraphEdge(PdfLineStroke()))),
            paragraph.copy(lines = listOf(PdfLineDrawing(0f, 0f, 10f, 0f))),
            paragraph.withCellRectangle(PdfCellRectangle(0f, 0f, 2f, 2f, ink, null)),
            paragraph.withEndDestinations(listOf(PdfDestination("end"))),
            paragraph.copy(spaceBefore = 2f),
            paragraph.copy(spaceAfter = 2f),
        )
        val invalid = incompatible.map(::cell) + listOf(
            PdfTableCell(listOf(paragraph, paragraph)),
            PdfTableCell(listOf(paragraph), verticalAlignment = PdfVerticalAlignment.CENTER),
        )
        for (value in invalid) {
            val result = assertThrows(PdfRenderException::class.java) { BottomToTopCellText.measure(value, 20f, metrics) }
            assertEquals("Rotated table cells require one ordinary text paragraph", result.message)
        }
    }

    private fun cell(value: PdfParagraph) = PdfTableCell(listOf(value)).withTextDirection(PdfCellTextDirection.BOTTOM_TO_TOP)
}
