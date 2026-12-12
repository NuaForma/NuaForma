package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfJustificationTest {
    private val style = PdfTextStyle("regular", 10f, underline = true)
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }

    @Test
    fun `only wrapped lines stretch interior spaces while final lines and source remain unchanged`() {
        val paragraph = PdfParagraph(listOf(PdfTextRun("aa bb cc dd ee", style)), format = PdfParagraphFormat(
            alignment = PdfAlignment.JUSTIFY, exactLineHeight = 12f))
        val page = PageLayouter.layout(PdfDocument(PdfPage(50f, 100f, PdfMargins(0f, 0f, 0f, 0f)), listOf(paragraph)), measurer)
        val lines = page.elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()
        assertEquals(2, lines.size)
        assertEquals(listOf("aa", " ", "bb", " ", "cc"), lines.first().map { it.text })
        assertEquals(listOf(0f, 10f, 20f, 30f, 40f), lines.first().map { it.x })
        assertEquals(listOf(10f, 10f), lines.first().filter { it.text == " " }.map { it.trailingDecorationWidth })
        assertEquals(listOf(0f, 10f, 15f), lines.last().map { it.x })
        assertEquals("aa bb cc dd ee", (paragraph.runs.single() as PdfTextRun).text)
    }

    @Test
    fun `single words and unwrapped paragraphs do not stretch and unsupported combinations remain explicit`() {
        val format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, exactLineHeight = 12f)
        val page = PdfPage(50f, 100f, PdfMargins(0f, 0f, 0f, 0f))
        val single = PdfParagraph(listOf(PdfTextRun("aa bb", style)), format = format)
        val result = PageLayouter.layout(PdfDocument(page, listOf(single)), measurer)
        assertEquals(listOf(0f, 10f, 15f), result.elements.filterIsInstance<PositionedText>().map { it.x })
        val tabbed = PdfParagraph(listOf(PdfTextRun("aa", style), PdfTab(style), PdfTextRun("bb cc dd", style)), format = format)
        val tabbedResult = PageLayouter.layout(PdfDocument(page, listOf(tabbed)), measurer)
        assertEquals(2, tabbedResult.elements.filterIsInstance<PositionedText>().map { it.baseline }.distinct().size)
        val bidi = single.copy(format = format.copy(textDirection = PdfTextDirection.RIGHT_TO_LEFT))
        assertThrows(PdfRenderException::class.java) { PageLayouter.layout(PdfDocument(page, listOf(bidi)), measurer) }
    }

    @Test
    fun `small deficits compress spaces before an ordinary justified line wraps`() {
        val format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, exactLineHeight = 12f)
        val plain = style.copy(underline = false)
        fun lines(text: String, width: Float, fraction: Float, alignment: PdfAlignment = PdfAlignment.JUSTIFY,
            label: PdfListLabel? = null): List<List<PositionedText>> {
            val paragraph = PdfParagraph(listOf(PdfTextRun(text, plain)), format = format.copy(alignment = alignment), listLabel = label)
                .withJustifiedSpaceCompression(fraction)
            val page = PdfPage(width, 100f, PdfMargins(0f, 0f, 0f, 0f))
            return PageLayouter.layout(PdfDocument(page, listOf(paragraph)), measurer).elements.filterIsInstance<PositionedText>()
                .groupBy { it.baseline }.values.toList()
        }
        val fitted = lines("aa bb cc dd", 38f, .245f)
        assertEquals(listOf("aa bb cc", "dd"), fitted.map { line -> line.joinToString("") { it.text } })
        assertEquals(listOf(0f, 10f, 14f, 24f, 28f), fitted.first().map { it.x })
        assertEquals(listOf(0f, 10f, 14f, 24f, 28f), lines("aa bb cc", 38f, .245f).single().map { it.x })
        assertEquals(listOf(0f, 10f, 15f), lines("aa bb", 38f, .245f).single().map { it.x })
        assertEquals(2, lines("aa bb cc", 37f, .245f).size)
        assertEquals(2, lines("aa bb cc", 38f, 0f).size)
        assertEquals(2, lines("aa bb cc", 38f, .245f, PdfAlignment.LEFT).size)
        val label = PdfListLabel(PdfListValue("list", 0, null, "1."), plain, tabStop = 20f, useParagraphTabStops = true)
        assertEquals(listOf(0f, 20f, 30f, 34f, 44f, 48f), lines("aa bb cc", 58f, .245f, label = label).single().map { it.x })
        assertEquals(2, lines("aa bb cc", 58f, .245f, label = label.copy(useParagraphTabStops = false)).size)
    }

    @Test
    fun `a Hebrew hanging indent widens the first line at the right side only`() {
        val plain = style.copy(underline = false)
        val page = PdfPage(140f, 120f, PdfMargins(20f, 20f, 20f, 20f))
        val format = PdfParagraphFormat(PdfAlignment.RIGHT, rightIndent = 20f, firstLineIndent = -12f,
            exactLineHeight = 14f, textDirection = PdfTextDirection.RIGHT_TO_LEFT)
        val paragraph = PdfParagraph(listOf(PdfTextRun("אבג דהו זחט יכל מנס עפצ קרש תאב", plain)), format = format)
        val result = FlowLayouter.layout(PdfDocument(page, listOf(paragraph), PdfFlow()), measurer).single()
        val widths = result.elements.filterIsInstance<PositionedText>().filter { it.text.isNotBlank() }
            .groupBy { it.baseline }.values.map { line -> line.maxOf { it.x + it.text.length * 5f } }
        assertTrue(widths.size > 1)
        assertEquals(112f, widths.first(), .001f)
        assertTrue(widths.drop(1).all { it == 100f })
        val outside = paragraph.copy(format = format.copy(firstLineIndent = -60f))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(outside), PdfFlow()), measurer)
        }.code)
    }

    @Test
    fun `Hebrew justified lines distribute spaces in visual order and end at the right edge`() {
        val plain = style.copy(underline = false)
        val page = PdfPage(50f, 100f, PdfMargins(0f, 0f, 0f, 0f))
        val format = PdfParagraphFormat(PdfAlignment.JUSTIFY, exactLineHeight = 12f,
            textDirection = PdfTextDirection.RIGHT_TO_LEFT)
        val paragraph = PdfParagraph(listOf(PdfTextRun("אב גד הו זח טי", plain)), format = format)
        val layout = PageLayouter.layout(PdfDocument(page, listOf(paragraph)), measurer)
        val lines = layout.elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()
        assertEquals(listOf("וה", " ", "דג", " ", "בא"), lines.first().map { it.text })
        assertEquals(listOf(0f, 10f, 20f, 30f, 40f), lines.first().map { it.x })
        assertEquals(listOf(25f, 35f, 40f), lines.last().map { it.x })
    }

    @Test
    fun `Hebrew soft breaks only expand spaces when the source enables it`() {
        val plain = style.copy(underline = false)
        val page = PdfPage(100f, 100f, PdfMargins(0f, 0f, 0f, 0f))
        val format = PdfParagraphFormat(PdfAlignment.JUSTIFY, exactLineHeight = 12f,
            textDirection = PdfTextDirection.RIGHT_TO_LEFT)
        val paragraph = PdfParagraph(listOf(PdfTextRun("אב גד הו", plain), PdfLineBreak(plain),
            PdfTextRun("זח טי", plain)), format = format)
        fun text(expanded: Boolean) = PageLayouter.layout(
            PdfDocument(page, listOf(paragraph.withSoftLineBreakJustification(expanded))), measurer,
        ).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()
        val expanded = text(true)
        val ragged = text(false)
        assertEquals(listOf(0f, 10f, 45f, 55f, 90f), expanded.first().map { it.x })
        assertEquals(listOf(60f, 70f, 75f, 85f, 90f), ragged.first().map { it.x })
        assertEquals(listOf(75f, 85f, 90f), ragged.last().map { it.x })
        assertEquals(ragged.last(), expanded.last())
    }

}
