package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.BoxLayouter
import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.PositionedBox
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfTextBoxAutoFitTest {
    private val page = PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f))
    private val style = PdfTextStyle("test", 10f)
    private val border = PdfBorder(.5f, PdfColor(0, 0, 0))
    private val padding = PdfMargins(2f, 3f, 4f, 1f)
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }

    private fun paragraph(text: String) = PdfParagraph(listOf(PdfTextRun(text, style)), spaceAfter = 0f,
        format = PdfParagraphFormat(exactLineHeight = 15f))

    private fun frame(height: Float, width: Float = 100f) = PdfTextBox(30f, 40f, width, height,
        listOf(paragraph("two words"), paragraph("short")), PdfBoxAnchor.PAGE, padding = padding, border = border)

    @Test
    fun `height fitting can shrink or grow cached frames without changing anchor or width`() {
        for (height in listOf(14f, 80f)) {
            val original = frame(height)
            val placed = BoxLayouter.layout(original.withAutoFit(PdfTextBoxAutoFit.HEIGHT), page, 0f, measurer)
            assertEquals(height, original.height)
            assertNull(original.autoFit)
            assertEquals(100f, placed.box.width, .002f)
            assertEquals(36.5f, placed.box.height, .002f)
            assertEquals(30f, placed.x)
            assertEquals(40f, placed.top)
            assertEquals(14.25f, placed.elements.filterIsInstance<PositionedText>().first().baseline, .002f)
        }
    }

    @Test
    fun `unwrapped paragraph frame clips only trailing spacing beyond the page`() {
        val label = paragraph("Label").copy(spaceAfter = 12f)
        val box = PdfTextBox(30f, 20f, 100f, 30f, listOf(label), PdfBoxAnchor.PARAGRAPH, padding = padding)
            .withAutoFit(PdfTextBoxAutoFit.HEIGHT)
        assertEquals(33f, BoxLayouter.layout(box, page, 0f, measurer).box.height, .002f)
        assertEquals(27f, BoxLayouter.layout(box, page, 153f, measurer).box.height, .002f)
        val error = assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(box, page, 162f, measurer) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
    }

    @Test
    fun `full width exclusion and pagination use measured frame height`() {
        fun layout(savedHeight: Float, addLine: Boolean = false): Pair<Float, Float> {
            val contents = listOf(paragraph("FIRST"), paragraph("SECOND")) +
                if (addLine) listOf(paragraph("THIRD")) else emptyList()
            val frame = PdfTextBox(20f, 0f, 260f, savedHeight, contents, PdfBoxAnchor.PARAGRAPH,
                padding = padding, border = border, wrap = PdfBoxWrap.TOP_BOTTOM)
                .withAutoFit(PdfTextBoxAutoFit.HEIGHT)
                .withWrapPadding(PdfMargins(0f, 0f, 5f, 0f))
            val blocks = List(5) { paragraph("ABOVE") } + frame + paragraph("BELOW")
            val pages = DocumentLayouter.plain(PdfDocument(page, blocks, PdfFlow()), measurer, PdfRenderControl()).pages
            val elements = pages.single().elements
            val frameHeight = elements.filterIsInstance<PositionedBox>().single().box.height
            val bodyBaseline = elements.filterIsInstance<PositionedText>().last().baseline
            return frameHeight to bodyBaseline
        }

        val short = layout(12f)
        val tall = layout(110f)
        val extra = layout(12f, addLine = true)
        assertEquals(short, tall)
        assertEquals(36.5f, short.first, .002f)
        assertEquals(15f, extra.first - short.first, .002f)
        assertEquals(15f, extra.second - short.second, .002f)
    }

    @Test
    fun `ordinary tables occupy available space above or below a paragraph anchored frame`() {
        val noMargins = PdfMargins(0f, 0f, 0f, 0f)
        val row = PdfTableRow(listOf(PdfTableCell(listOf(paragraph("CELL")))))
        val table = PdfTable(listOf(260f), listOf(row), cellMargins = noMargins, border = null)
        fun frame(offset: Float) = PdfTextBox(20f, offset, 260f, 20f, listOf(paragraph("FRAME")),
            PdfBoxAnchor.PARAGRAPH, padding = noMargins, wrap = PdfBoxWrap.TOP_BOTTOM)
            .withWrapPadding(PdfMargins(0f, 0f, 5f, 0f))
        fun baseline(vararg contents: PdfBlock): Float {
            val document = PdfDocument(page, contents.toList(), PdfFlow())
            return DocumentLayouter.plain(document, measurer, PdfRenderControl()).pages.single().elements
                .filterIsInstance<PositionedText>().single { it.text == "CELL" }.baseline
        }

        val normal = baseline(table)
        assertEquals(normal, baseline(frame(30f), table), .001f)
        assertEquals(30f, baseline(frame(5f), table) - normal, .001f)
        val twoRows = PdfTable(listOf(260f), List(2) { row }, cellMargins = noMargins, border = null)
        val split = assertThrows(PdfRenderException::class.java) { baseline(frame(25f), twoRows) }
        assertEquals("Tables split around a wrapped frame are not qualified", split.message)
    }

    @Test
    fun `unwrapped fitting resolves the longest text line and rejects a frame wider than its physical page`() {
        for (width in listOf(15f, 100f)) {
            val placed = BoxLayouter.layout(frame(30f, width).withAutoFit(PdfTextBoxAutoFit.WIDTH_AND_HEIGHT), page, 0f, measurer)
            assertEquals(49.5f, placed.box.width, .002f)
            assertEquals(36.5f, placed.box.height, .002f)
        }
        val invalid = PdfTextBox(30f, 40f, 40f, 40f,
            listOf(paragraph("A".repeat(80))), PdfBoxAnchor.PAGE, padding = padding)
            .withAutoFit(PdfTextBoxAutoFit.WIDTH_AND_HEIGHT)
        val error = assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(invalid, page, 0f, measurer) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
    }
}
