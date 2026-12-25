package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class InlineTextFrameLayoutTest {
    private val style = PdfTextStyle("fixture", 10f)
    private val page = PdfPage(200f, 240f, PdfMargins(20f, 20f, 20f, 20f))
    private val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
    private val noPadding = PdfMargins(0f, 0f, 0f, 0f)
    private val frame = PdfTextBox(0f, 0f, 60f, 24f, listOf(PdfParagraph(listOf(PdfTextRun("Frame", style)),
        format = PdfParagraphFormat(exactLineHeight = 12f))), padding = noPadding)

    private fun paragraph(format: PdfParagraphFormat = PdfParagraphFormat()) =
        PdfParagraph(listOf(PdfTextRun(" ", style)), format = format)

    @Test
    fun `dedicated inline frames preserve alignment clearance and minimum height`() {
        val positions = mapOf(PdfAlignment.LEFT to 38f, PdfAlignment.JUSTIFY to 38f,
            PdfAlignment.CENTER to 70.5f, PdfAlignment.RIGHT to 103f)
        for ((alignment, left) in positions) {
            val format = PdfParagraphFormat(alignment = alignment, leftIndent = 10f, rightIndent = 12f, firstLineIndent = 5f)
            val padding = PdfMargins(4f, 5f, 6f, 3f)
            val minimum = paragraph(format).withMinimumLineHeight(40f)
            assertEquals(InlineTextFrameLayout.Line(left, 10f, 40f),
                InlineTextFrameLayout.measure(frame.withInlineParagraph(minimum, padding), minimum, page, metrics))
            val automatic = paragraph(format.copy(automaticLineSpacing = PdfAutomaticLineSpacing(1.5f)))
            assertEquals(InlineTextFrameLayout.Line(left, 4f, 39f),
                InlineTextFrameLayout.measure(frame.withInlineParagraph(automatic, padding), automatic, page, metrics))
        }
        val host = paragraph()
        assertEquals(InlineTextFrameLayout.Line(20f, 0f, 24f),
            InlineTextFrameLayout.measure(frame.withInlineParagraph(host), host, page, metrics))
    }

    @Test
    fun `inline frames reject mismatched line policies and report the physical width limit`() {
        for (format in listOf(PdfParagraphFormat(exactLineHeight = 20f),
            PdfParagraphFormat(textDirection = PdfTextDirection.RIGHT_TO_LEFT),
            PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(.95f)))) {
            val host = paragraph(format)
            val error = assertThrows(PdfRenderException::class.java) {
                InlineTextFrameLayout.measure(frame.withInlineParagraph(host), host, page, metrics)
            }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        }
        val host = paragraph(PdfParagraphFormat(leftIndent = 70f, rightIndent = 45f))
        val err = assertThrows(PdfRenderException::class.java) {
            InlineTextFrameLayout.measure(frame.withInlineParagraph(host), host, page, metrics)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, err.code)
        assertEquals("Inline text frame exceeds the line width; required=60.0 pt; available=45.0 pt", err.message)
    }

    @Test
    fun `opted in wide frames start at the text edge and stay within the physical page`() {
        val padding = PdfMargins(4f, 5f, 6f, 3f)
        for (alignment in PdfAlignment.entries) {
            val host = paragraph(PdfParagraphFormat(alignment = alignment, leftIndent = 70f, rightIndent = 45f))
                .withInlineFrameMarginOverflow(true)
            assertEquals(InlineTextFrameLayout.Line(93f, 4f, 34f),
                InlineTextFrameLayout.measure(frame.withInlineParagraph(host, padding), host, page, metrics))
        }
        val edge = paragraph(PdfParagraphFormat(leftIndent = 120f)).withInlineFrameMarginOverflow(true)
        val failure = assertThrows(PdfRenderException::class.java) {
            InlineTextFrameLayout.measure(frame.withInlineParagraph(edge, padding), edge, page, metrics)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        assertEquals("Inline text frame exceeds the page width; required=68.0 pt; available=60.0 pt", failure.message)
    }

    @Test
    fun `inline frame model refuses visible content and floating frame combinations`() {
        val host = paragraph()
        val text = frame.paragraphs.single()
        for (box in listOf(
            PdfTextBox(0f, 0f, 60f, 24f, listOf(text), anchor = PdfBoxAnchor.PAGE),
            PdfTextBox(1f, 0f, 60f, 24f, listOf(text)),
            PdfTextBox(0f, 1f, 60f, 24f, listOf(text)),
            PdfTextBox(0f, 0f, 60f, 24f, listOf(text), rotation = 25f),
            PdfTextBox(0f, 0f, 60f, 24f, listOf(text), wrap = PdfBoxWrap.TOP_BOTTOM),
            frame.withAutoFit(PdfTextBoxAutoFit.WIDTH_AND_HEIGHT),
            PdfTextBox(0f, 0f, 60f, 24f, listOf(text), verticalAlignment = PdfVerticalAlignment.CENTER)
                .withVisibleTextOverflow(true),
        )) assertEquals("Inline text frames require fixed unrotated geometry", assertThrows(IllegalArgumentException::class.java) {
            box.withInlineParagraph(host)
        }.message)
        for (content in listOf(text, PdfParagraph(listOf(PdfPageNumber(style))), host.withBackground(PdfColor(1, 2, 3)),
            host.withEndDestinations(listOf(PdfDestination("after-frame"))))) {
            assertEquals("Inline text frames require an otherwise empty paragraph", assertThrows(IllegalArgumentException::class.java) {
                frame.withInlineParagraph(content)
            }.message)
        }
    }

    @Test
    fun `inline autofit reserves the measured height instead of the saved rectangle`() {
        val host = paragraph()
        val fitted = frame.withAutoFit(PdfTextBoxAutoFit.HEIGHT).withInlineParagraph(host)
        val line = InlineTextFrameLayout.measure(fitted, host, page, metrics)
        val content = frame.paragraphs.single()
        val expectedHeight = requireNotNull(content.format.exactLineHeight) + content.spaceAfter
        assertEquals(expectedHeight, line.height, .01f)
        val flow = FlowLayouter.layout(PdfDocument(page, listOf(fitted), PdfFlow()), metrics)
        val placed = flow.single().elements.filterIsInstance<PositionedBox>().single()
        assertEquals(expectedHeight, placed.box.height, .01f)
        assertEquals(frame.width, placed.box.width)
    }

    @Test
    fun `body flow moves inline frames at a forced break or when the remaining space is too short`() {
        val before = PdfParagraph(listOf(PdfTextRun("Before", style)), format = PdfParagraphFormat(exactLineHeight = 180f))
        for (forced in listOf(false, true)) {
            val host = paragraph(PdfParagraphFormat(pageBreakBefore = forced))
            val pages = FlowLayouter.layout(PdfDocument(page, listOf(before, frame.withInlineParagraph(host)), PdfFlow()), metrics)
            assertEquals(2, pages.size)
            assertEquals("Before", pages.first().elements.filterIsInstance<PositionedText>().single().text)
            val positioned = pages.last().elements.filterIsInstance<PositionedBox>().single()
            assertEquals(20f, positioned.x)
            assertEquals(20f, positioned.top)
        }
    }

    @Test
    fun `fixed inline frames preserve visible overflow without increasing their body line advance`() {
        val text = (1..5).map { index ->
            PdfParagraph(listOf(PdfTextRun("Line$index", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 12f))
        }
        val inline = PdfTextBox(0f, 0f, 60f, 24f, text, padding = noPadding)
            .withVisibleTextOverflow(true).withInlineParagraph(paragraph())
        val after = PdfParagraph(listOf(PdfTextRun("After", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 12f))
        val placed = FlowLayouter.layout(PdfDocument(page, listOf(inline, after), PdfFlow()), metrics).single()
        val box = placed.elements.filterIsInstance<PositionedBox>().single()
        assertEquals(24f, box.box.height)
        assertEquals(60f, box.contentHeight)
        assertEquals(text.size, box.elements.filterIsInstance<PositionedText>().size)
        assertEquals(61.6f, placed.elements.filterIsInstance<PositionedText>().single().baseline, .001f)

        val nearBottom = after.copy(format = PdfParagraphFormat(exactLineHeight = 174f))
        val error = assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(nearBottom, inline), PdfFlow()), metrics)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        assertTrue(error.message.orEmpty().contains("physical page"))
    }

    @Test
    fun `keep with next reserves a dedicated inline frame before moving the heading`() {
        val filler = PdfParagraph(listOf(PdfTextRun("Filler", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 168f))
        val heading = PdfParagraph(listOf(PdfTextRun("Heading", style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val ordinary = frame.withInlineParagraph(paragraph())
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(filler, heading, ordinary), PdfFlow()), metrics)
        assertEquals(2, pages.size)
        assertEquals("Filler", pages.first().elements.filterIsInstance<PositionedText>().single().text)
        assertEquals("Heading", pages.last().elements.filterIsInstance<PositionedText>().single().text)
        assertEquals(34f, pages.last().elements.filterIsInstance<PositionedBox>().single().top)
    }

    @Test
    fun `an inline frame stays with ordinary text unless that text starts on a forced new page`() {
        val filler = PdfParagraph(listOf(PdfTextRun("Filler", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 170f))
        val host = paragraph(PdfParagraphFormat(keepWithNext = true)).copy(spaceAfter = 0f)
        val kept = frame.withInlineParagraph(host)
        for (forced in listOf(false, true)) {
            val after = PdfParagraph(listOf(PdfTextRun("After", style)), spaceAfter = 0f,
                format = PdfParagraphFormat(exactLineHeight = 14f, pageBreakBefore = forced))
            val pages = FlowLayouter.layout(PdfDocument(page, listOf(filler, kept, after), PdfFlow()), metrics)
            assertEquals(2, pages.size)
            assertEquals(!forced, pages.last().elements.any { it is PositionedBox })
            assertEquals("After", pages.last().elements.filterIsInstance<PositionedText>().single().text)
        }
    }

    @Test
    fun `a keep chain continues from a heading through an inline frame to the next paragraph`() {
        val filler = PdfParagraph(listOf(PdfTextRun("Filler", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 156f))
        val heading = PdfParagraph(listOf(PdfTextRun("Heading", style)), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val kept = frame.withInlineParagraph(paragraph(PdfParagraphFormat(keepWithNext = true)).copy(spaceAfter = 0f))
        val after = PdfParagraph(listOf(PdfTextRun("After", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 14f))
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(filler, heading, kept, after), PdfFlow()), metrics)
        assertEquals(2, pages.size)
        assertEquals(listOf("Filler"), pages.first().elements.filterIsInstance<PositionedText>().map { it.text })
        assertEquals(listOf("Heading", "After"), pages.last().elements.filterIsInstance<PositionedText>().map { it.text })
        assertEquals(34f, pages.last().elements.filterIsInstance<PositionedBox>().single().top)
    }

    @Test
    fun `a wrapped frame can move without the preceding kept heading`() {
        val filler = PdfParagraph(listOf(PdfTextRun("Filler", style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 168f))
        val heading = PdfParagraph(listOf(PdfTextRun("Heading", style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val wrapped = PdfTextBox(20f, 0f, 160f, 48f, frame.paragraphs, padding = noPadding,
            wrap = PdfBoxWrap.TOP_BOTTOM)
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(filler, heading, wrapped), PdfFlow()), metrics)
        assertEquals(2, pages.size)
        assertEquals(listOf("Filler", "Heading"), pages.first().elements.filterIsInstance<PositionedText>().map { it.text })
        assertEquals(20f, pages.last().elements.filterIsInstance<PositionedBox>().single().top)
    }

    @Test
    fun `page artwork leaves keep-with-next in body text flow`() {
        val filler = PdfParagraph(listOf(PdfTextRun("Filler", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 178f))
        val heading = PdfParagraph(listOf(PdfTextRun("Heading", style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val artwork = PdfTextBox(30f, 90f, frame.width, frame.height, frame.paragraphs,
            anchor = PdfBoxAnchor.PAGE, padding = noPadding)
        for (forced in listOf(false, true)) {
            val after = PdfParagraph(listOf(PdfTextRun("After", style)), 0f, 0f,
                PdfParagraphFormat(exactLineHeight = 14f, pageBreakBefore = forced))
            val pages = FlowLayouter.layout(PdfDocument(page, listOf(filler, heading, artwork, after), PdfFlow()), metrics)
            assertEquals(2, pages.size)
            assertEquals(if (forced) listOf("Filler", "Heading") else listOf("Filler"),
                pages.first().elements.filterIsInstance<PositionedText>().map { it.text })
            assertEquals(if (forced) listOf("After") else listOf("Heading", "After"),
                pages.last().elements.filterIsInstance<PositionedText>().map { it.text })
            val box = pages[if (forced) 0 else 1].elements.filterIsInstance<PositionedBox>().single()
            assertEquals(30f, box.x)
            assertEquals(90f, box.top)
        }
    }

    @Test
    fun `body flow rejects an inline frame larger than a fresh page and incompatible wrapping`() {
        val host = paragraph()
        val tall = PdfTextBox(0f, 0f, 60f, 220f, frame.paragraphs).withInlineParagraph(host)
        val tooTall = assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(tall), PdfFlow()), metrics)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, tooTall.code)
        val wrapped = PdfTextBox(20f, 0f, 160f, 24f, frame.paragraphs, padding = noPadding, wrap = PdfBoxWrap.TOP_BOTTOM)
        val overlapping = assertThrows(PdfRenderException::class.java) {
            FlowLayouter.layout(PdfDocument(page, listOf(wrapped, frame.withInlineParagraph(host)), PdfFlow()), metrics)
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, overlapping.code)
        assertEquals("Inline frames combined with other wrapping objects are not qualified", overlapping.message)
    }
}
