package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfFrameWithFootnoteTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(320f, 360f, PdfMargins(20f, 20f, 20f, 20f))
    private val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }

    private fun paragraph(vararg runs: PdfInline) =
        PdfParagraph(runs.toList(), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 14f))

    private fun document(frameTop: Float, emptyFirstPageNoteRegion: Boolean = false): PdfDocument {
        val definition = PdfNote("note", PdfNoteKind.FOOTNOTE, PdfListValue("notes", 0, 1, "1"),
            listOf(paragraph(PdfNoteLabel(style), PdfTextRun(" note value", style))))
        val frame = PdfTextBox(60f, frameTop, 130f, 24f, listOf(paragraph(PdfTextRun("Fixed shape", style))),
            PdfBoxAnchor.PAGE, padding = PdfMargins(2f, 2f, 2f, 2f))
        val owning = paragraph(PdfTextRun("Body", style), PdfNoteCall("call", definition.id, style))
        val blocks = if (emptyFirstPageNoteRegion) listOf(frame, paragraph(PdfTextRun("First", style)),
            owning.copy(format = owning.format.copy(pageBreakBefore = true))) else listOf(frame, owning)
        return PdfDocument(page, blocks, PdfFlow(), notes = listOf(definition))
    }

    @Test
    fun fixedBodyFrameCanPaintAboveNotesAndOnPagesWithoutNotes() {
        val normal = ReferenceLayouter.layout(document(100f), measure, PdfRenderControl())
        assertEquals(1, normal.pages.size)
        val frame = normal.pages.single().elements.filterIsInstance<PositionedBox>().single()
        assertEquals(100f, frame.top)
        assertTrue(DocumentLayouter.texts(normal.pages[0].elements).any { it.span?.id == "call" })
        val separate = ReferenceLayouter.layout(document(320f, emptyFirstPageNoteRegion = true), measure, PdfRenderControl())
        assertEquals(2, separate.pages.size)
        assertEquals(320f, separate.pages[0].elements.filterIsInstance<PositionedBox>().single().top)
    }

    @Test
    fun crossingTheRealFootnoteRegionRetainsAnExplicitFailure() {
        val failure = assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(document(320f), measure, PdfRenderControl())
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertEquals("Floating text frame overlaps the reserved footnote area", failure.message)
    }

    @Test
    fun `a fixed frame between kept text blocks leaves room for the footnote`() {
        val source = document(100f)
        val filler = paragraph(PdfTextRun("First page", style)).copy(format = PdfParagraphFormat(exactLineHeight = 298f))
        val heading = paragraph(PdfTextRun("Heading", style)).copy(format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val layout = ReferenceLayouter.layout(PdfDocument(page, listOf(filler, heading) + source.blocks,
            PdfFlow(), notes = source.notes), measure, PdfRenderControl())
        assertEquals(2, layout.pages.size)
        assertEquals("First page", DocumentLayouter.texts(layout.pages.first().elements).joinToString("") { it.text })
        val second = layout.pages.last()
        assertEquals(100f, second.elements.filterIsInstance<PositionedBox>().single().top)
        val texts = DocumentLayouter.texts(second.elements)
        assertTrue(texts.any { it.text == "Heading" })
        val call = texts.single { it.span?.id == "call" }
        assertTrue(texts.filter { it.baseline > call.baseline }.joinToString("") { it.text }.contains("note value"))
    }

    @Test
    fun `one or two fixed full width leading frames leave room for their following note call`() {
        val source = document(100f)
        val owning = source.blocks.last()
        fun frame(top: Float, width: Float = 280f) = PdfTextBox(20f, top, width, 28f,
            listOf(paragraph(PdfTextRun("Wrapped frame", style))), PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.TOP_BOTTOM)
        fun layOut(vararg frames: PdfTextBox) = ReferenceLayouter.layout(
            PdfDocument(page, frames.toList() + owning, PdfFlow(), notes = source.notes), measure, PdfRenderControl())

        for (count in 1..2) {
            val frames = List(count) { frame(20f + it * 28f) }
            val layout = layOut(*frames.toTypedArray()).pages.single()
            val boxes = layout.elements.filterIsInstance<PositionedBox>()
            assertEquals(frames.map { it.top }, boxes.map { it.top })
            val runs = DocumentLayouter.texts(layout.elements)
            val call = runs.single { it.span?.id == "call" }
            assertTrue(call.baseline > boxes.last().top + boxes.last().box.height)
            assertTrue(runs.filter { it.baseline > call.baseline }.joinToString("") { it.text }.contains("note value"))
        }

        for (frames in listOf(arrayOf(frame(20f, 260f)), arrayOf(frame(32f)), arrayOf(frame(20f), frame(40f)))) {
            val error = assertThrows(PdfRenderException::class.java) { layOut(*frames) }
            assertEquals("Wrapped frames with notes are not qualified", error.message)
        }
    }
}
