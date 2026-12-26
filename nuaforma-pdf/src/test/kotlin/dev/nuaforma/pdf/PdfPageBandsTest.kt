package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.FlowLayouter
import dev.nuaforma.pdf.internal.PageLayout
import dev.nuaforma.pdf.internal.PositionedBox
import dev.nuaforma.pdf.internal.PositionedImage
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfPageBandsTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(240f, 180f, PdfMargins(30f, 20f, 30f, 20f))
    private fun p(text: String) = PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
    private fun band(text: String) = PdfPageBand(8f, 20f, listOf(p(text)))
    private fun variants(id: String, image: Boolean = false): PdfFlow {
        fun pair(label: String): PdfPageBands {
            val runs = mutableListOf<PdfInline>(PdfTextRun("F-$label-$id ", style), PdfPageNumber(style))
            if (image && label == "FIRST") runs += PdfImageRun(PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 12f, 12f))
            return PdfPageBands(band("H-$label-$id"), PdfPageBand(8f, 20f, listOf(PdfParagraph(runs, 0f, 0f, PdfParagraphFormat(exactLineHeight = 18f)))))
        }
        val odd = pair("ODD")
        return PdfFlow(odd.header, odd.footer, firstPageBands = pair("FIRST"), evenPageBands = pair("EVEN"))
    }
    private fun sequence(policy: PdfFlow) = PdfPageSequence(page, List(24) { p("Body ${it + 1}") }, policy)

    @Test
    fun `continuation bands start with the next physical page and retain page numbering`() {
        val footer = PdfPageBand(25f, 60f, listOf(PdfParagraph(
            listOf(PdfTextRun("Continuation ", style), PdfPageNumber(style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 24f),
        ))).withContentReservation()
        val second = p("Opening second page").let { it.copy(format = it.format.copy(pageBreakBefore = true)) }
        val nextPage = p("Continuation third page").let { it.copy(format = it.format.copy(pageBreakBefore = true)) }
        val blocks = listOf(p("Opening first page"), second, p("Continuation shares second page"), nextPage)
        val sequence = PdfPageSequence(page, blocks, PdfFlow(footer = band("Opening footer")))
            .withContinuationLayout(null, PdfPageBands(footer = footer), 2)
        val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }

        val layout = dev.nuaforma.pdf.internal.DocumentLayouter.plain(PdfDocument(listOf(sequence)), measure, PdfRenderControl())

        assertEquals(3, layout.pages.size)
        assertEquals(listOf(30f, 30f, 49f), layout.pages.map { it.page.margins.bottom })
        val text = layout.pages.map { page ->
            page.elements.filterIsInstance<PositionedText>().joinToString("") { it.text }.filterNot(Char::isWhitespace)
        }
        assertTrue(text[0].contains("Openingfooter"), text[0])
        assertTrue(text[1].contains("Openingfooter"), text[1])
        assertTrue(text[1].contains("Continuationsharessecondpage"), text[1])
        assertFalse(text[1].contains("Continuation3"), text[1])
        assertFalse(text[2].contains("Openingfooter"), text[2])
        assertTrue(text[2].contains("Continuation3"), text[2])
    }

    @Test
    fun `successive margin changes apply only to new pages and keep the final footer switch`() {
        fun newPage(name: String) = p(name).let { it.copy(format = it.format.copy(pageBreakBefore = true)) }
        val blocks = listOf(p("Opening"), p("First continuation"), newPage("Middle"),
            p("Second continuation"), newPage("Closing"))
        val middle = page.margins.copy(top = 42f, bottom = 33f)
        val closing = page.margins.copy(top = 51f, bottom = 36f)
        val sequence = PdfPageSequence(page, blocks, PdfFlow(footer = band("Opening footer")))
            .withContinuationLayout(closing, PdfPageBands(footer = band("Closing footer")), 3)
            .withPageMarginChanges(listOf(PdfPageMarginChange(1, middle)))
        val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val document = dev.nuaforma.pdf.internal.DocumentTransforms.normalized(PdfDocument(listOf(sequence)))
        val layout = dev.nuaforma.pdf.internal.DocumentLayouter.plain(document, measure, PdfRenderControl())

        assertEquals(listOf(page.margins, middle, closing), layout.pages.map { it.page.margins })
        val text = layout.pages.map { page ->
            page.elements.filterIsInstance<PositionedText>().joinToString("") { it.text }.filterNot(Char::isWhitespace)
        }
        assertTrue(text[0].contains("Firstcontinuation") && text[0].contains("Openingfooter"))
        assertTrue(text[1].contains("Secondcontinuation") && text[1].contains("Openingfooter"))
        assertTrue(text[2].contains("Closingfooter") && !text[2].contains("Openingfooter"))

        val latest = sequence.withPageMarginChanges(listOf(PdfPageMarginChange(1, middle), PdfPageMarginChange(2, closing)))
        val switchedOnSamePage = dev.nuaforma.pdf.internal.DocumentLayouter.plain(PdfDocument(listOf(latest)), measure, PdfRenderControl())
        assertEquals(listOf(page.margins, closing, closing), switchedOnSamePage.pages.map { it.page.margins })

        val reserved = PdfPageSequence(page, blocks, PdfFlow(footer = band("Reserved footer").withContentReservation()))
            .withPageMarginChanges(listOf(PdfPageMarginChange(1, middle), PdfPageMarginChange(3, closing)))
        val reservedLayout = dev.nuaforma.pdf.internal.DocumentLayouter.plain(PdfDocument(listOf(reserved)), measure, PdfRenderControl())
        assertEquals(listOf(page.margins.top, middle.top, closing.top), reservedLayout.pages.map { it.page.margins.top })
    }

    @Test
    fun `header side wrapping clears an unprinted leading line without moving body text`() {
        val plain = PdfPageBand(8f, 90f, listOf(p("Header"))).withContentReservation()
        val guarded = plain.withSideWrapBottom(38f)
        val blank = p(" ")
        val visible = p("First printable line")
        val body = listOf(blank, visible)
        val engine = PdfEngine()
        fun render(header: PdfPageBand, content: List<PdfParagraph>) =
            engine.render(PdfDocument(page, content, PdfFlow(header = header)), FoundationLetter.fonts())

        fun pixels(bytes: ByteArray) = Loader.loadPDF(bytes).use { pdf ->
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        }

        assertArrayEquals(pixels(render(plain, body)), pixels(render(guarded, body)))
        val deeperWrap = plain.withSideWrapBottom(50f)
        val twoBlankLines = listOf(blank, blank, visible)
        assertArrayEquals(pixels(render(plain, twoBlankLines)), pixels(render(deeperWrap, twoBlankLines)))
        assertThrows(PdfRenderException::class.java) { render(deeperWrap, body) }

        for (blocked in listOf(listOf(visible), listOf(blank.withBackground(PdfColor(255, 0, 0)), visible))) {
            val error = assertThrows(PdfRenderException::class.java) { render(guarded, blocked) }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        }
    }

    @Test
    fun `RTL tabs in headers use the right edge of the paragraph or its cell`() {
        val format = PdfParagraphFormat(exactLineHeight = 14f, alignment = PdfAlignment.RIGHT, leftIndent = -2.85f,
            textDirection = PdfTextDirection.RIGHT_TO_LEFT, tabs = PdfTabSettings(listOf(PdfTabStop(40f))))
        val content = PdfParagraph(listOf(PdfTab(style), PdfTextRun("שלום עולם", style)), format = format)
        val table = PdfTable(listOf(200f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(content))))),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 3f) }
        fun bands(block: PdfBlock) = FlowLayouter.bandContent(PdfPageBand(8f, 45f, listOf(block)), page, 1, 1, 1, metrics)
            .first.filterIsInstance<PositionedText>().map { it.text to it.x }

        assertEquals(bands(content), bands(table))
        assertEquals(135f, bands(content).minOf { it.second }, .001f)
        assertTrue(bands(content.copy(runs = listOf(PdfTab(style)))).all { it.first.isBlank() })
    }

    @Test
    fun `a full-width wrap moves intersecting empty header lines below the artwork`() {
        val blank = p(" ")
        val fixedRule = PdfLineDrawing(36f, 13f, 86f, 13f, PdfLineStroke(width = 1f),
            pageX = true, pageY = true, behindText = false, paragraphWrap = null,
            drawingOrder = PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, groupMemberOrder = 0))
        val header = PdfPageBand(8f, 90f, listOf(blank.copy(lines = listOf(fixedRule)), blank))
            .withContentReservation(38f)
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 3f) }
        fun height(wrapStart: Float? = null) =
            FlowLayouter.bandContent(header.withLeadingWrapTop(wrapStart), page, 1, 1, 1, metrics).second

        assertEquals(28f, height(), .001f)
        assertEquals(58f, height(12f), .001f)
        assertEquals(44f, height(25f), .001f)
        assertEquals(28f, height(36f), .001f)
    }

    @Test
    fun `a sole compressed blank band reserves its actual height without adding ink`() {
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 3f) }
        val format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(14f / 240f))
        val blank = p(" ").copy(format = format)
        fun content(vararg blocks: PdfParagraph) = FlowLayouter.bandContent(
            PdfPageBand(8f, 20f, blocks.toList()).withContentReservation(), page, 1, 1, 1, metrics, footer = true)

        val (elements, height) = content(blank)
        assertTrue(elements.isEmpty())
        assertEquals(.7f, height, .001f)
        val visible = p("Visible").copy(format = format)
        val painted = blank.withBackground(PdfColor(255, 255, 0))
        for (blocks in listOf(arrayOf(visible), arrayOf(painted), arrayOf(blank, p("Footer")))) {
            val error = assertThrows(PdfRenderException::class.java) { content(*blocks) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        }
    }

    @Test
    fun `a compressed page band mark keeps fixed artwork and its actual reservation`() {
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 3f) }
        val format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(14f / 240f))
        val pixels = FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png")
        val image = PdfAnchoredImage(PdfImage(pixels, 12f, 12f), 45f, 9f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 2))
        val frame = PdfTextBox(80f, 6f, 50f, 20f, listOf(p("Frame")), PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f))
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 1))
        val blank = p(" ").copy(format = format, anchoredImages = listOf(image))

        fun content(blocks: List<PdfBlock>, footer: Boolean) = FlowLayouter.bandContent(
            PdfPageBand(29.5f, 20f, blocks).withContentReservation(), page, 1, 1, 1, metrics, footer = footer)

        val visible = p("Visible").copy(format = format, anchoredImages = listOf(image))
        val relative = blank.copy(anchoredImages = listOf(image.copy(anchor = PdfBoxAnchor.PARAGRAPH)))
        val variants = listOf(listOf(blank), listOf(frame, blank.copy(anchoredImages = emptyList())), listOf(frame, blank))
        for (footer in listOf(false, true)) {
            for (blocks in variants) {
                val (items, height) = content(blocks, footer)
                assertEquals(.7f, height, .001f)
                assertTrue(items.none { it is PositionedText })
                assertEquals(if (frame in blocks) 6f else null, items.filterIsInstance<PositionedBox>().singleOrNull()?.top)
                val hasPicture = blocks.filterIsInstance<PdfParagraph>().single().anchoredImages.isNotEmpty()
                assertEquals(if (hasPicture) 9f else null, items.filterIsInstance<PositionedImage>().singleOrNull()?.top)
            }
            for (owner in listOf(visible, relative)) {
                val error = assertThrows(PdfRenderException::class.java) { content(listOf(frame, owner), footer) }
                assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
            }
        }
    }

    @Test
    fun `fixed footer artwork allows a contained transparent label in its saved stacking order`() {
        val padding = PdfMargins(0f, 0f, 0f, 0f)
        val path = PdfFillPath(PdfPathPoint(0f, 0f), listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(100f, 0f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(100f, 28f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 28f)),
        ))
        val artwork = PdfTextBox(20f, 149f, 100f, 28f, listOf(p(" ")), PdfBoxAnchor.PAGE,
            padding = padding, fill = PdfColor(234, 166, 43)).withBackgroundPath(path)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 2))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 3f) }

        fun label(left: Float, order: Long) = PdfTextBox(left, 154f, 70f, 17f, listOf(p("Label")),
            PdfBoxAnchor.PAGE, padding = padding).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, order))

        fun content(label: PdfTextBox) = FlowLayouter.bandContent(
            PdfPageBand(2f, 25f, listOf(label, artwork)).withContentReservation(),
            page, 1, 1, 1, metrics, footer = true,
        )

        val (items, height) = content(label(28f, 3))
        val boxes = items.filterIsInstance<PositionedBox>()
        assertEquals(2, boxes.size)
        assertEquals(0f, height)
        assertTrue(boxes.all { it.pageY })
        assertEquals(listOf(3L, 2L), boxes.map { it.box.drawingOrder?.stackingOrder })
        for (invalid in listOf(label(28f, 1), label(100f, 3))) {
            val error = assertThrows(PdfRenderException::class.java) { content(invalid) }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        }
    }

    @Test
    fun `a first-page header enlarges only the first page body margin`() {
        val tall = PdfPageBand(24f, 35f, listOf(p("Header 1"), p("Header 2"))).withContentReservation()
        val nextPage = PdfParagraphFormat(exactLineHeight = 14f, pageBreakBefore = true)
        val blocks = listOf(p("First"), p("Second").copy(format = nextPage), p("Third").copy(format = nextPage))
        val flow = PdfFlow(firstPageBands = PdfPageBands(header = tall))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, flow), FoundationLetter.fonts())).use { pdf ->
            assertEquals(3, pdf.numberOfPages)
            val baselines = mutableListOf<Float>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    if (text.unicode in setOf("F", "S", "T")) baselines += text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(3, baselines.size)
            assertEquals(22f, baselines[0] - baselines[1], .001f)
            assertEquals(baselines[1], baselines[2], .001f)
        }
    }

    @Test
    fun `an even-page footer reserves body space only on even pages`() {
        val tall = PdfPageBand(20f, 50f, List(3) { p("Footer") }).withContentReservation()
        val flow = PdfFlow(evenPageBands = PdfPageBands(footer = tall))
        val blocks = List(21) { p("Body ${it + 1}") }
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, flow), FoundationLetter.fonts())).use { pdf ->
            assertEquals(3, pdf.numberOfPages)
            for ((index, count) in listOf(8, 6, 7).withIndex()) {
                val text = PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }.getText(pdf)
                assertEquals(count, text.lineSequence().count { it.startsWith("Body ") })
                assertEquals(index == 1, text.contains("Footer"))
            }
        }
    }

    @Test
    fun `a paragraph wrapping a picture continues at the next page body margin`() {
        val tall = PdfPageBand(24f, 35f, listOf(p("Header 1"), p("Header 2"))).withContentReservation()
        val picture = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 24f, 24f)
        val anchor = PdfAnchoredImage(picture, 20f, 0f, PdfBoxAnchor.PARAGRAPH, PdfImageWrap.BOTH)
        val ending = p("Ending")
        val paragraph = p("Repeated word ".repeat(34)).copy(anchoredImages = listOf(anchor))
        val flow = PdfFlow(firstPageBands = PdfPageBands(header = tall))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph, ending), flow), FoundationLetter.fonts())).use { pdf ->
            val positions = (1..2).map { number ->
                var baseline: Float? = null
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        if (text.unicode in setOf("R", "w") && baseline == null) baseline = text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.apply { startPage = number; endPage = number }.getText(pdf)
                requireNotNull(baseline)
            }
            assertEquals(22f, positions[0] - positions[1], .001f)
            assertTrue(PDFTextStripper().getText(pdf).contains("Ending"))
        }
    }

    @Test
    fun `a single Roman-numbered page never measures an unused even-page footer`() {
        val number = PdfParagraph(listOf(PdfPageNumber(style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val footer = PdfPageBand(25f, 24f, listOf(number)).withContentReservation()
        val flow = PdfFlow(evenPageBands = PdfPageBands(footer = footer))
        val sequence = PdfPageSequence(page, listOf(p("Body")), flow, PdfPageNumbering(3999, format = PdfNumberFormat.UPPER_ROMAN))
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals("Body", PDFTextStripper().getText(pdf).trim())
        }
    }

    @Test
    fun `a physical section page count does not replace the overall document count in a repeated band`() {
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        val runs = listOf(PdfPageNumber(style), PdfTextRun("/", style), PdfPageCount(style),
            PdfTextRun("/", style), PdfSequencePageCount(style))
        val footer = PdfPageBand(8f, 20f, listOf(PdfParagraph(runs, 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))))
        val flow = PdfFlow(footer = footer)
        val pages = List(2) { PageLayout(page, emptyList()) }
        val decorated = FlowLayouter.decorate(pages, flow, firstPageNumber = 3, totalPages = 8, measurer = metrics)
        assertEquals(listOf("3/8/2", "4/8/2"), decorated.map { layout ->
            layout.elements.filterIsInstance<PositionedText>().joinToString("") { it.text }
        })
        for ((start, total) in listOf(1 to 0, 1 to 33, -1 to 2, 9_999 to 2, 1 to 1)) {
            assertThrows(IllegalArgumentException::class.java) {
                FlowLayouter.decorate(pages, flow, start, total, metrics)
            }
        }
    }

    @Test fun `an unpainted final table mark can fit within the nominal bottom margin`() {
        val footer = PdfPageBand(24f, 20f, listOf(p("Footer"))).withContentReservation()
        val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p("Table")))),
            minimumHeight = 98.2f)), border = null)
        val blank = p(" ")
        val tall = blank.copy(format = PdfParagraphFormat(exactLineHeight = 15f))
        val highlighted = blank.copy(runs = listOf(PdfTextRun(" ", style.withBackground(PdfColor(255, 255, 0)))))
        for ((last, pages) in listOf(listOf(blank) to 1, listOf(tall) to 2, listOf(p("Visible")) to 2,
            listOf(highlighted) to 2, listOf(blank, blank) to 2)) {
            val document = PdfDocument(page, listOf(table) + last, PdfFlow(footer = footer))
            Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
                assertEquals(pages, pdf.numberOfPages)
            }
        }
    }

    @Test fun `first page overrides even selection and restarts at each range while parity stays global`() {
        val policy = variants("A", true)
        Loader.loadPDF(PdfEngine().render(PdfDocument(List(3) { sequence(policy) }), FoundationLetter.fonts())).use { pdf ->
            assertEquals(9, pdf.numberOfPages)
            for ((i, label) in listOf("FIRST", "EVEN", "ODD", "FIRST", "ODD", "EVEN", "FIRST", "EVEN", "ODD").withIndex()) {
                val text = PDFTextStripper().apply { startPage = i + 1; endPage = i + 1 }.getText(pdf)
                assertTrue(text.contains("H-$label-A")); assertTrue(text.contains("F-$label-A ${i + 1}"))
                for (other in listOf("FIRST", "EVEN", "ODD") - label) assertFalse(text.contains("H-$other-A"))
                assertEquals(label == "FIRST", pdf.getPage(i).resources.xObjectNames.any { pdf.getPage(i).resources.getXObject(it) is PDImageXObject })
            }
        }
    }

    @Test fun `explicit empty pairs suppress bands while absent policies retain shared bands`() {
        val default = PdfFlow(band("SHARED HEADER"), band("SHARED FOOTER"))
        for ((policy, expected) in listOf(default to listOf(true,true,true), default.copy(firstPageBands = PdfPageBands(), evenPageBands = PdfPageBands()) to listOf(false,false,true))) {
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence(policy))), FoundationLetter.fonts())).use { pdf ->
                for (i in expected.indices) {
                    val text = PDFTextStripper().apply { startPage = i + 1; endPage = i + 1 }.getText(pdf)
                    assertEquals(expected[i], text.contains("SHARED HEADER")); assertEquals(expected[i], text.contains("SHARED FOOTER"))
                }
            }
        }
    }

    @Test
    fun `overlapping header boxes paint in explicit layer and stacking order`() {
        val blue = PdfColor(49, 92, 140)
        val coral = PdfColor(204, 99, 88)
        val foreground = PdfDrawingLayer.FOREGROUND
        val background = PdfDrawingLayer.BACKGROUND
        val first = PdfTextBox(36f, 10f, 105f, 23f, listOf(p("Blue")), PdfBoxAnchor.PAGE, fill = blue)
            .withDrawingOrder(PdfDrawingOrder(foreground, 20))
        val second = PdfTextBox(68f, 11f, 105f, 23f, listOf(p("Coral")), PdfBoxAnchor.PAGE, fill = coral)
        val paper = PdfPage(240f, 180f, PdfMargins(40f, 20f, 30f, 20f))

        fun render(order: PdfDrawingOrder) = PdfEngine().render(
            PdfDocument(paper, listOf(p("Body")), PdfFlow(header = PdfPageBand(0f, 36f, listOf(first, second.withDrawingOrder(order))))),
            FoundationLetter.fonts(),
        )

        for ((order, color) in listOf(
            PdfDrawingOrder(foreground, 21) to coral,
            PdfDrawingOrder(foreground, 19) to blue,
            PdfDrawingOrder(background, 21) to blue,
        )) {
            Loader.loadPDF(render(order)).use { pdf ->
                val painted = PDFRenderer(pdf).renderImageWithDPI(0, 72f).getRGB(114, 24)
                val expected = color.red shl 16 or (color.green shl 8) or color.blue
                assertEquals(expected, painted and 0xFFFFFF)
            }
        }
        val ambiguous = assertThrows(PdfRenderException::class.java) { render(PdfDrawingOrder(foreground, 20)) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, ambiguous.code)
    }

    @Test fun `variant resources participate in global budgets and selected bands validate fonts`() {
        val large = band("x".repeat(50_001))
        assertThrows(IllegalArgumentException::class.java) {
            PdfDocument(page, listOf(p("Body")), PdfFlow(firstPageBands = PdfPageBands(large), evenPageBands = PdfPageBands(large)))
        }
        val image = PdfPageBand(8f, 20f, listOf(PdfImage(ByteArray(4_000_000), 12f, 12f)))
        val policy = PdfFlow(image, image, firstPageBands = PdfPageBands(image, image), evenPageBands = PdfPageBands(image))
        assertThrows(IllegalArgumentException::class.java) { PdfEngine().render(PdfDocument(page, listOf(p("Body")), policy), FoundationLetter.fonts()) }
        val missing = PdfPageBand(8f, 20f, listOf(PdfParagraph(listOf(PdfTextRun("Missing", PdfTextStyle("absent", 10f))), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))))
        assertEquals(PdfFailureCode.FONT_UNAVAILABLE, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(listOf(sequence(PdfFlow(evenPageBands = PdfPageBands(footer = missing))))), FoundationLetter.fonts())
        }.code)
    }

    @Test fun `shared engine retains request specific first even odd stories under concurrency`() {
        val engine = PdfEngine(); val fonts = FoundationLetter.fonts(); val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0..7).map { id -> pool.submit {
                Loader.loadPDF(engine.render(PdfDocument(List(2) { sequence(variants(id.toString())) }), fonts)).use { pdf ->
                    assertEquals(6, pdf.numberOfPages)
                    val text = PDFTextStripper().getText(pdf)
                    assertTrue(text.contains("H-FIRST-$id") && text.contains("H-EVEN-$id") && text.contains("H-ODD-$id"))
                    for (other in 0..7) if (other != id) assertFalse(text.contains("H-FIRST-$other"))
                }
            } }
            jobs.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS)) }
    }
}
