package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.BoxLayouter
import dev.nuaforma.pdf.internal.FlowLayouter
import dev.nuaforma.pdf.internal.PositionedRectangle
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfVisibleTextBoxOverflowTest {
    private val page = PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f))
    private val style = PdfTextStyle("test", 10f)
    private val measure = TextMeasurer { content, _ -> TextMetrics(content.length * 5f, 8f, 2f) }

    private fun frame(top: Float = 40f, alignment: PdfVerticalAlignment = PdfVerticalAlignment.TOP) =
        PdfTextBox(48f, top, 100f, 24f, (1..3).map { line ->
            PdfParagraph(listOf(PdfTextRun("Line $line", style)), spaceAfter = 0f,
                format = PdfParagraphFormat(exactLineHeight = 16f))
        }, PdfBoxAnchor.PAGE, padding = PdfMargins(2f, 2f, 2f, 2f),
            border = PdfBorder(0.5f, PdfColor(0, 0, 0)), verticalAlignment = alignment)

    @Test
    fun `excess text starts at the top and leaves the frame rectangle unchanged`() {
        for (alignment in PdfVerticalAlignment.entries) {
            val placed = BoxLayouter.layout(frame(alignment = alignment).withVisibleTextOverflow(true), page, 0f, measure)
            assertEquals(24f, placed.elements.filterIsInstance<PositionedRectangle>().single().height)
            assertEquals(50f, placed.contentHeight)
            val baselines = placed.elements.filterIsInstance<PositionedText>().map { it.baseline }.distinct()
            assertEquals(3, baselines.size)
            baselines.zipWithNext { before, after -> assertEquals(16f, after - before, .001f) }
            assertTrue(baselines.first() < 24f && baselines.last() > 24f)
        }
    }

    @Test
    fun `default overflow and the physical page boundary retain measured failures`() {
        val normal = assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(frame(), page, 0f, measure) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, normal.code)
        assertEquals("Text exceeds frame content height; required=48.0 pt; available=20.0 pt", normal.message)
        val physical = assertThrows(PdfRenderException::class.java) {
            BoxLayouter.layout(frame(170f).withVisibleTextOverflow(true), page, 0f, measure)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, physical.code)
        assertEquals("Text below the frame exceeds the physical page; required=50.0 pt; available=30.0 pt", physical.message)
        assertThrows(IllegalArgumentException::class.java) {
            frame().withVisibleTextOverflow(true).withAutoFit(PdfTextBoxAutoFit.HEIGHT)
        }
    }

    @Test
    fun `top aligned paragraph frames can paint below their fixed wrap rectangle`() {
        fun wrapped(height: Float, anchor: PdfBoxAnchor = PdfBoxAnchor.PARAGRAPH) = PdfTextBox(20f, 12f, 260f, height, (1..2).map { index ->
            PdfParagraph(listOf(PdfTextRun("Line $index", style)), spaceAfter = 0f,
                format = PdfParagraphFormat(exactLineHeight = 10f))
        }, anchor, padding = PdfMargins(2f, 2f, 4f, 2f), wrap = PdfBoxWrap.TOP_BOTTOM)

        val placed = BoxLayouter.layout(wrapped(23f).withVisibleTextOverflow(true), page, 20f, measure)
        assertEquals(23f, placed.contentHeight)
        assertEquals(23f, placed.elements.filterIsInstance<PositionedRectangle>().single().height)
        assertEquals(2, placed.elements.filterIsInstance<PositionedText>().map { it.baseline }.distinct().size)

        val below = BoxLayouter.layout(wrapped(21f).withVisibleTextOverflow(true), page, 20f, measure)
        assertEquals(21f, below.elements.filterIsInstance<PositionedRectangle>().single().height)
        assertEquals(22f, below.contentHeight)
        assertEquals(2, below.elements.filterIsInstance<PositionedText>().map { it.baseline }.distinct().size)

        val beyond = assertThrows(PdfRenderException::class.java) {
            BoxLayouter.layout(wrapped(21f).withVisibleTextOverflow(true), page, 167f, measure)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, beyond.code)
        assertEquals("Text below the frame exceeds the physical page; required=22.0 pt; available=21.0 pt", beyond.message)
        assertThrows(IllegalArgumentException::class.java) {
            wrapped(21f, PdfBoxAnchor.PAGE).withVisibleTextOverflow(true)
        }
    }

    @Test
    fun `fixed full-width page frames retain their rectangle when only paragraph spacing exceeds the inset`() {
        val paragraph = wrappedParagraph(1).copy(spaceAfter = 14f)
        val padded = PdfTextBox(20f, 20f, 260f, 22f, listOf(paragraph), PdfBoxAnchor.PAGE,
            padding = PdfMargins(2f, 2f, 2f, 2f), verticalAlignment = PdfVerticalAlignment.CENTER, wrap = PdfBoxWrap.TOP_BOTTOM)
        val placed = BoxLayouter.layout(padded, page, 0f, measure)
        val top = PdfTextBox(20f, 20f, 260f, 22f, listOf(paragraph.copy(spaceAfter = 0f)), PdfBoxAnchor.PAGE,
            padding = padded.padding, wrap = PdfBoxWrap.TOP_BOTTOM)
        val control = BoxLayouter.layout(top, page, 0f, measure)
        assertEquals(22f, placed.contentHeight)
        assertEquals(control.elements, placed.elements)

        val tooShort = PdfTextBox(20f, 20f, 260f, 13f, listOf(paragraph), PdfBoxAnchor.PAGE,
            padding = padded.padding, wrap = PdfBoxWrap.TOP_BOTTOM)
        val rejected = assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(tooShort, page, 0f, measure) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, rejected.code)
    }

    @Test
    fun `paragraph keep lines places the entire paragraph below a wrapped frame`() {
        val wrapped = PdfTextBox(20f, 12f, 260f, 23f, listOf(wrappedParagraph(1)),
            PdfBoxAnchor.PARAGRAPH, wrap = PdfBoxWrap.TOP_BOTTOM)
        val kept = wrappedParagraph(3, keepLines = true)
        val laidOut = FlowLayouter.layout(PdfDocument(page, listOf(wrapped, kept), PdfFlow()), measure).single()
        val text = laidOut.elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("Body1", "Body2", "Body3"), text.map { it.text })
        assertEquals(listOf(63f, 73f, 83f), text.map { it.baseline })
    }

    @Test
    fun `an unproved wrapped paragraph keep across pages is rejected`() {
        val wrapped = PdfTextBox(20f, 125f, 260f, 23f, listOf(wrappedParagraph(1)),
            PdfBoxAnchor.PARAGRAPH, wrap = PdfBoxWrap.TOP_BOTTOM)
        val failure = assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(wrapped, wrappedParagraph(14, keepLines = true)), PdfFlow()), measure)
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertTrue(failure.message.orEmpty().contains("fit on the current page"))
    }

    private fun wrappedParagraph(length: Int, keepLines: Boolean = false): PdfParagraph {
        val styleRuns = buildList {
            for (line in 1..length) {
                if (line > 1) add(PdfLineBreak(style))
                add(PdfTextRun("Body$line", style))
            }
        }
        return PdfParagraph(styleRuns, spaceAfter = 0f,
            format = PdfParagraphFormat(keepLines = keepLines, exactLineHeight = 10f))
    }
}
