package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfTextBackgroundTest {
    private val yellow = PdfColor(255, 255, 0)
    private val style = PdfTextStyle("regular", 10f).withBackground(yellow)

    @Test
    fun `background is immutable and retained by existing copy and decoration methods`() {
        val plain = PdfTextStyle("regular", 10f)
        assertNull(plain.background)
        assertEquals(plain, style.withBackground(null))
        assertEquals(plain.hashCode(), style.withBackground(null).hashCode())
        for (copy in listOf(style.copy(size = 12f), style.withCharacterSpacing(1f), style.withSyntheticBold(true),
            style.withFontFeatures(PdfFontFeatures()), style.withStrikethrough(true))) assertEquals(yellow, copy.background)
        assertNotEquals(plain, style)
        assertTrue(style.toString().contains("background="))
    }

    @Test
    fun `background follows the entire physical line including superscript and justified gaps`() {
        val page = PdfPage(180f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        val superscript = style.copy(baselineShift = 4f)
        val paragraph = PdfParagraph(listOf(PdfTextRun("AA BB CC DD EE FF GG", superscript)), 0f, 0f,
            PdfParagraphFormat(PdfAlignment.JUSTIFY, exactLineHeight = 30f))
        val measured = PageLayouter.layout(PdfDocument(page, listOf(paragraph)), TextMeasurer { text, s ->
            TextMetrics(text.length * 8f, 10f + s.baselineShift, 2f - s.baselineShift)
        })
        val texts = measured.elements.filterIsInstance<PositionedText>()
        assertTrue(texts.any { it.trailingDecorationWidth != null })
        for (text in texts) {
            assertEquals(30f, text.background!!.height)
            assertEquals(24f, text.background.ascent)
            val rectangle = TextBackgrounds.rectangle(text, page.width, page.height)!!
            assertEquals(text.baseline - 24f, rectangle.top)
        }
    }

    @Test
    fun `a font metric background is independent of the physical line height`() {
        val page = PdfPage(180f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        val shaded = style.withFontMetricBackground(true).copy(size = 12f)
        assertNotEquals(style.copy(size = 12f), shaded)
        assertEquals(style.copy(size = 12f), shaded.withFontMetricBackground(false))
        val paragraph = PdfParagraph(listOf(PdfTextRun("Shade", shaded)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 30f))
        val measured = PageLayouter.layout(PdfDocument(page, listOf(paragraph)), TextMeasurer { text, _ ->
            TextMetrics(text.length * 8f, 9f, 3f, lineGap = 1f)
        })
        val text = measured.elements.filterIsInstance<PositionedText>().single()
        val rectangle = requireNotNull(TextBackgrounds.rectangle(text, page.width, page.height))
        assertEquals(30f, measured.lineBoxes.single().height)
        assertEquals(text.baseline - 10f, rectangle.top)
        assertEquals(13f, rectangle.height)
        assertEquals(40f, rectangle.width)
    }

    @Test
    fun `opaque backgrounds are artifacts without replacing embedded searchable text`() {
        val paragraph = PdfParagraph(listOf(PdfTextRun("VISIBLE", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 30f))
        val document = PdfDocument(PdfPage(200f, 150f, PdfMargins(20f, 20f, 20f, 20f)), listOf(paragraph))
        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            assertTrue(PDFTextStripper().getText(pdf).contains("VISIBLE"))
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertEquals(0xFFFF00, image.getRGB(21, 21) and 0xFFFFFF)
            assertEquals(0xFFFFFF, image.getRGB(100, 21) and 0xFFFFFF)
            val stream = pdf.getPage(0).contents.use { it.readBytes().decodeToString() }
            assertTrue(Regex("/Artifact\\s+BMC").containsMatchIn(stream))
            assertTrue(pdf.getPage(0).resources.fontNames.all { pdf.getPage(0).resources.getFont(it).isEmbedded })
        }
    }

    @Test
    fun `neighboring identical text borders share one rule and advance following searchable text`() {
        val page = PdfPage(200f, 150f, PdfMargins(20f, 20f, 20f, 20f))
        val border = PdfRunBorder(PdfBorder(.5f, PdfColor(0, 0, 0)), 1f)
        val boxed = style.withRunBorder(border)
        val format = PdfParagraphFormat(exactLineHeight = 18f)
        val plain = style.withBackground(null)
        val block = PdfParagraph(listOf(PdfTextRun("A ", plain), PdfTextRun("BO", boxed),
            PdfTextRun("X", boxed), PdfTextRun(" Z", plain)), 0f, 0f, format)
        assertNull(style.runBorder)
        assertEquals(border, boxed.copy(size = 11f).runBorder)
        val document = PdfDocument(page, listOf(block))
        val measured = PageLayouter.layout(document, TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 10f, 2f) })
        val text = measured.elements.filterIsInstance<PositionedText>()
        val shared = text.single { it.style.runBorder != null }
        assertEquals("BOX", shared.text)
        assertEquals(31.5f, shared.x)
        assertEquals(53f, text.last().x)
        val rectangle = requireNotNull(TextBackgrounds.border(shared, page.width, page.height))
        assertEquals(30.25f, rectangle.x)
        assertEquals(17.5f, rectangle.width)
        assertEquals(border.stroke, rectangle.border)
        val automatic = PdfDocument(page, listOf(block.copy(format = PdfParagraphFormat(
            automaticLineSpacing = PdfAutomaticLineSpacing(1f)))))
        val natural = PageLayouter.layout(automatic, TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 10f, 2f) })
        assertEquals(31.5f, natural.elements.filterIsInstance<PositionedText>().first().baseline)
        assertEquals(15f, natural.lineBoxes.single().height)

        val mixed = block.copy(runs = listOf(PdfTextRun("A", boxed), PdfTextRun("B", boxed.copy(size = 12f))))
        val rejected = assertThrows(PdfRenderException::class.java) {
            PageLayouter.layout(PdfDocument(page, listOf(mixed)), TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 10f, 2f) })
        }
        assertEquals("A shared run border requires matching text styles", rejected.message)
        val narrow = PdfPage(60f, 150f, page.margins)
        val wrapping = block.copy(runs = listOf(PdfTextRun("AB CD", boxed)))
        val overflow = assertThrows(PdfRenderException::class.java) {
            PageLayouter.layout(PdfDocument(narrow, listOf(wrapping)), TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 10f, 2f) })
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, overflow.code)
        assertTrue(overflow.message!!.contains("A run border cannot span physical lines"))

        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            assertEquals("A BOX Z", PDFTextStripper().getText(pdf).trim().replace(Regex("""\s+"""), " "))
            val stream = pdf.getPage(0).contents.use { it.readBytes().decodeToString() }
            assertTrue(stream.contains("0.5 w"))
        }
    }

    @Test
    fun `a bordered blank field keeps its stroke and advance before more text`() {
        val page = PdfPage(200f, 150f, PdfMargins(20f, 20f, 20f, 20f))
        val stroke = PdfBorder(.5f, PdfColor(0, 0, 0))
        val space = PdfTextRun("    ", style.withRunBorder(PdfRunBorder(stroke, 0f)))
        val plain = style.withBackground(null)
        val block = PdfParagraph(listOf(PdfTextRun("A", plain), space, PdfTextRun("B", plain)),
            format = PdfParagraphFormat(exactLineHeight = 18f))
        val metrics = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 10f, 2f) }
        val texts = PageLayouter.layout(PdfDocument(page, listOf(block)), metrics).elements.filterIsInstance<PositionedText>()
        val blank = texts.single { it.style.runBorder != null }
        val edge = requireNotNull(TextBackgrounds.border(blank, page.width, page.height))
        assertEquals(stroke, edge.border)
        assertEquals(20.5f, edge.width, .001f)
        assertEquals(46f, texts.single { it.text == "B" }.x, .001f)
    }

    @Test
    fun `bordered trailing spaces carry no paint or advance before a manual break or a paragraph end`() {
        val page = PdfPage(200f, 150f, PdfMargins(20f, 20f, 20f, 20f))
        val box = style.withRunBorder(PdfRunBorder(PdfBorder(.5f, PdfColor(0, 0, 0)), 0f))
        val plain = style.withBackground(null)
        val first = PdfTextRun("Before", plain)
        val second = PdfTextRun("After", plain)
        val lineBreak = PdfLineBreak(plain)
        val blank = PdfTextRun("    ", box)
        val metrics = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 10f, 2f) }
        val format = PdfParagraphFormat(exactLineHeight = 18f)
        fun layout(runs: List<PdfInline>) = PageLayouter.layout(PdfDocument(page, listOf(PdfParagraph(runs, format = format))), metrics)
            .elements.filterIsInstance<PositionedText>()
        val actual = layout(listOf(first, blank, lineBreak, second, blank))
        assertTrue(actual.none { it.background != null || it.style.runBorder != null })
        assertEquals(layout(listOf(first, lineBreak, second)).filter { it.text.isNotBlank() },
            actual.filter { it.text.isNotBlank() })
    }

    @Test
    fun `translated rectangles retain their baseline offset and reject each physical edge`() {
        val text = PositionedText("X", style, 10f, 20f, background = TextBackground(10f, 8f, 12f))
        val moved = FlowLayouter.translate(text, 5f, 7f) as PositionedText
        assertEquals(PositionedRectangle(15f, 19f, 10f, 12f, yellow, null), TextBackgrounds.rectangle(moved, 100f, 100f))
        for (bad in listOf(text.copy(x = -1f), text.copy(x = 95f), text.copy(baseline = 1f), text.copy(baseline = 99f))) {
            val failure = assertThrows(PdfRenderException::class.java) { TextBackgrounds.rectangle(bad, 100f, 100f) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
            assertTrue(failure.message!!.contains("required="))
        }
        assertNull(TextBackgrounds.rectangle(text.copy(style = style.withBackground(null)), 100f, 100f))
    }

}
