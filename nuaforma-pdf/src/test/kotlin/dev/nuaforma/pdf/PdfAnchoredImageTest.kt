package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PdfAnchoredImageTest {
    private val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
    private val style = PdfTextStyle("regular", 10f)
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
    private fun image(crop: PdfImageCrop = PdfImageCrop()): PdfImage {
        val pixels = BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 40) for (x in 0 until 40) pixels.setRGB(x, y, if (x < 20) Color.RED.rgb else Color.BLUE.rgb)
        return PdfImage(ByteArrayOutputStream().also { ImageIO.write(pixels, "png", it) }.toByteArray(), 50f, 40f, crop)
    }
    private fun paragraph(text: String, anchors: List<PdfAnchoredImage> = emptyList(), format: PdfParagraphFormat = PdfParagraphFormat(exactLineHeight = 14f)) =
        PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f, format, anchoredImages = anchors)
    private fun layout(blocks: List<PdfBlock>, count: Int = 8) = FlowLayouter.layout(PdfDocument(page, blocks, PdfFlow(maxPages = count)), measurer)

    @Test fun `square wrapping narrows intersecting lines and restores the complete text region below the image`() {
        for ((wrap, left) in listOf(PdfImageWrap.RIGHT to 20f, PdfImageWrap.LEFT to 130f, PdfImageWrap.LARGEST to 20f)) {
            val pages = layout(listOf(paragraph("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen", listOf(
                PdfAnchoredImage(image(), left, 0f, wrap = wrap, distances = PdfMargins(0f, 5f, 0f, 5f))))))
            val texts = pages.single().elements.filterIsInstance<PositionedText>()
            assertTrue(texts.any { it.baseline < 60f })
            assertTrue(texts.any { it.baseline >= 70f && it.x == 20f })
            texts.filter { it.baseline - 8f < 60f }.forEach {
                if (left == 20f) assertTrue(it.x >= 75f) else assertTrue(it.x + it.text.length * 5 <= 125.001f)
            }
            assertEquals("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen", texts.groupBy { it.baseline }.values.joinToString(" ") { line -> line.joinToString("") { it.text } }.trim())
        }
    }

    @Test fun `a sloping picture contour changes the text edge on each intersecting line`() {
        val points = listOf(PdfImageWrapPoint(.12f, 0f), PdfImageWrapPoint(.25f, 0f), PdfImageWrapPoint(1f, 1f),
            PdfImageWrapPoint(0f, 1f), PdfImageWrapPoint(.12f, 0f))
        val contour = PdfImageWrapContour(points)
        val picture = PdfAnchoredImage(image(), 20f, 0f, wrap = PdfImageWrap.RIGHT,
            distances = PdfMargins(0f, 5f, 0f, 0f)).withWrapContour(contour)
        val text = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen"
        val rows = layout(listOf(paragraph(text, listOf(picture)))).single().elements.filterIsInstance<PositionedText>()
            .groupBy { it.baseline }.values.toList()
        assertTrue(rows.size >= 4)
        for ((index, left) in listOf(50.625f, 63.75f, 75f, 20f).withIndex()) {
            assertEquals(left, rows[index].minOf { it.x }, .001f)
        }
        assertEquals(text, rows.joinToString(" ") { row -> row.joinToString("") { it.text } }.trim())
        assertEquals(contour, picture.withDrawingOrder(null).copy().wrapContour)
        assertThrows(IllegalArgumentException::class.java) {
            PdfImageWrapContour(points.take(2) + PdfImageWrapPoint(.2f, .5f) + points.drop(2))
        }
    }

    @Test fun `paragraph anchored images follow page breaks and move with their paragraph at a page boundary`() {
        val anchor = PdfAnchoredImage(image(), 20f, 0f)
        val pages = layout(List(9) { paragraph("preceding") } + paragraph("anchor remains with this paragraph", listOf(anchor)))
        assertEquals(2, pages.size)
        assertFalse(pages.first().elements.any { it is PositionedImage })
        assertEquals(20f, pages.last().elements.filterIsInstance<PositionedImage>().single().top)
        assertTrue(pages.last().elements.filterIsInstance<PositionedText>().all { it.baseline >= 68f })
        val explicit = layout(listOf(paragraph("before"), paragraph("after", listOf(anchor), PdfParagraphFormat(exactLineHeight = 14f, pageBreakBefore = true))))
        assertEquals(2, explicit.size)
        assertTrue(explicit.first().elements.none { it is PositionedImage })
    }

    @Test
    fun `a standalone page break leaves the floating image with its original paragraph`() {
        val picture = PdfAnchoredImage(image(), 110f, 0f, wrap = PdfImageWrap.BOTH)
        val cover = paragraph("Cover", listOf(picture))
        val pageBreak = PdfParagraph(listOf(PdfPageBreak(style.copy(size = 36f))))
        val body = paragraph("Destination")
        val result = layout(listOf(cover, pageBreak, body))

        assertEquals(2, result.size)
        assertEquals(layout(listOf(cover)).single().elements, result.first().elements)
        assertEquals(layout(listOf(body)).single().elements, result.last().elements)
        assertEquals(layout(listOf(cover)).single().elements, layout(listOf(cover, pageBreak)).single().elements)
        val merged = pageBreak.copy(runs = listOf(PdfTextRun("Intervening text", style)) + pageBreak.runs)
        assertThrows(PdfRenderException::class.java) { layout(listOf(cover, merged, body)) }
    }

    @Test
    fun `a fixed picture and vertical label share their paragraph without reserving text space`() {
        val foreground = PdfDrawingLayer.FOREGROUND
        val picture = PdfAnchoredImage(image(), 30f, 20f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(foreground, 3))
        val owner = paragraph("Anchor text", listOf(picture))
            .copy(semantics = PdfBlockSemantics("owner"), spaceBefore = 4f)
        val label = PdfTextBox(40f, 30f, 40f, 12f, listOf(PdfParagraph(
            listOf(PdfTextRun("Label", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 12f))),
            rotation = -90f, padding = PdfMargins(0f, 0f, 0f, 0f))
            .withAnchorParagraph("owner").withDrawingOrder(PdfDrawingOrder(foreground, 4))
        val before = paragraph("Before")
        val after = paragraph("After")
        val stacked = layout(listOf(before, label, owner, after)).single().elements
        val plain = layout(listOf(before, owner, after)).single().elements
        assertEquals(plain.filterIsInstance<PositionedText>(), stacked.filterIsInstance<PositionedText>())
        val ordinaryPicture = plain.filterIsInstance<PositionedImage>().single()
        val coAnchoredPicture = stacked.filterIsInstance<PositionedImage>().single()
        assertEquals(ordinaryPicture.x, coAnchoredPicture.x, .001f)
        assertEquals(ordinaryPicture.top - 4f, coAnchoredPicture.top, .001f)
        val box = stacked.filterIsInstance<PositionedBox>().single()
        assertEquals(64f, box.top, .001f)
        assertEquals(4L, box.box.drawingOrder?.stackingOrder)
        val tied = label.withDrawingOrder(PdfDrawingOrder(foreground, 3))
        assertThrows(PdfRenderException::class.java) { layout(listOf(before, tied, owner, after)) }
    }

    @Test
    fun `an unwrapped backdrop can paint into the bottom margin without moving body text`() {
        val preceding = List(9) { paragraph("Preceding") }
        val backdrop = PdfAnchoredImage(image(), 30f, 8f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 3))
        val owner = paragraph("Owner", listOf(backdrop))
        val elements = layout(preceding + owner).single().elements
        assertEquals(154f, elements.filterIsInstance<PositionedImage>().single().top)
        assertEquals(layout(preceding + paragraph("Owner")).single().elements.filterIsInstance<PositionedText>(),
            elements.filterIsInstance<PositionedText>())
        val foreground = backdrop.withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 3))
        assertEquals(2, layout(preceding + paragraph("Owner", listOf(foreground))).size)
        assertEquals(2, layout(preceding + paragraph("Owner", listOf(backdrop.copy(top = 16f)))).size)
    }

    @Test
    fun `an unwrapped foreground logo can paint below the body from an empty paragraph`() {
        val preceding = List(9) { paragraph("Preceding") }
        val logo = PdfAnchoredImage(image(), 30f, 12f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 3))
        val following = paragraph("Following")
        val owner = paragraph(" ", listOf(logo))
        val plain = layout(preceding + paragraph(" ") + following).single().elements
        val rendered = layout(preceding + owner + following).single().elements
        assertEquals(158f, rendered.filterIsInstance<PositionedImage>().single().top, .001f)
        assertEquals(plain.filterIsInstance<PositionedText>(), rendered.filterIsInstance<PositionedText>())
        assertEquals(2, layout(preceding + paragraph("Painted owner", listOf(logo))).size)
        assertEquals(2, layout(preceding + paragraph(" ", listOf(logo.copy(top = 30f)))).size)
    }

    @Test
    fun `an inline picture moves to the next page when it cannot fit around a floating image`() {
        val resource = image()
        val anchored = PdfAnchoredImage(resource.withPlacement(160f, 130f, resource.crop), 20f, 5f, wrap = PdfImageWrap.BOTH)
        val inline = PdfImageRun(resource.withPlacement(156f, 115f, resource.crop)).withLineClipping(true)
        val owner = paragraph(" ", listOf(anchored))
        val following = PdfParagraph(listOf(inline), spaceAfter = 0f, format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        val pages = layout(listOf(owner, following))
        assertEquals(2, pages.size)
        val first = pages[0].elements.filterIsInstance<PositionedImage>().single()
        val second = pages[1].elements.filterIsInstance<PositionedImage>().single()
        assertEquals(25f, first.top, .001f)
        assertTrue(second.top in 20f..25f)
        assertEquals(layout(listOf(following)).single().elements.filterIsInstance<PositionedImage>().single(), second)
    }

    @Test
    fun `a single inline body picture can use the space of a right text indent`() {
        val resource = image()
        fun picture(width: Float) = PdfImageRun(resource.withPlacement(width, 40f, resource.crop)).withLineClipping(true)
        val format = PdfParagraphFormat(rightIndent = 6f, automaticLineSpacing = PdfAutomaticLineSpacing())
        val isolated = PdfParagraph(listOf(picture(160f)), format = format)
        val ordinary = layout(listOf(isolated.copy(format = format.copy(rightIndent = 0f))))
        assertEquals(ordinary, layout(listOf(isolated)))
        assertThrows(PdfRenderException::class.java) {
            layout(listOf(isolated.copy(runs = listOf(picture(161f)))))
        }
        assertThrows(PdfRenderException::class.java) {
            layout(listOf(isolated.copy(runs = listOf(PdfTextRun("Caption", style), picture(160f)))))
        }
    }

    @Test
    fun `a wrapped picture keeps its background raster when layout assigns an image identity`() {
        val picture = PdfAnchoredImage(image(), 56f, 35f, wrap = PdfImageWrap.BOTH)
            .withWrapInsets(PdfMargins(0f, 0f, 0f, 0f)).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 2))
        val owner = paragraph("Owner", listOf(picture)).copy(semantics = PdfBlockSemantics("owner"))
        val paint = PdfImageRun(image()).withLineClipping(true).withBaselineShift(-8f)
        val fill = PdfParagraph(listOf(paint), 0f, 0f, PdfParagraphFormat(exactLineHeight = 40f))
        val frame = PdfTextBox(20f, 0f, 50f, 40f, listOf(fill), padding = PdfMargins(0f, 0f, 0f, 0f))
            .withAnchorParagraph("owner").withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 1))
        val document = PdfDocument(page, listOf(frame, owner), PdfFlow())
        val elements = ReferenceLayouter.layout(document, measurer, PdfRenderControl()).pages.single().elements
        assertEquals(55f, elements.filterIsInstance<PositionedImage>().single().top, .001f)
        val background = elements.filterIsInstance<PositionedBox>().single()
        assertEquals(PdfDrawingLayer.BACKGROUND, background.box.drawingOrder?.layer)
        assertEquals(PdfSemanticRole.FIGURE, background.elements.filterIsInstance<PositionedImage>().single().image.semantics?.role)
        assertEquals("Owner", elements.filterIsInstance<PositionedText>().single().text)
    }

    @Test
    fun `a full-width picture can cover an unpainted page-anchored table at the end of a section`() {
        fun table(background: PdfColor? = null) = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(
            PdfTableCell(listOf(paragraph(" ")), background = background)))), border = null).withPageRelativeTopOffset(60f)
        val source = image()
        val picture = PdfAnchoredImage(source.withPlacement(160f, 70f, source.crop), 20f, 15f, wrap = PdfImageWrap.BOTH)
        val opening = paragraph("Opening")
        val owner = paragraph(" ", listOf(picture))
        val plain = layout(listOf(opening, owner)).single().elements
        val withBlankTable = layout(listOf(opening, table(), owner)).single().elements
        assertEquals(plain.filterIsInstance<PositionedImage>(), withBlankTable.filterIsInstance<PositionedImage>())
        assertEquals(plain.filterIsInstance<PositionedText>().filter { it.text.isNotBlank() },
            withBlankTable.filterIsInstance<PositionedText>().filter { it.text.isNotBlank() })

        val paintedTable = table(PdfColor(230, 230, 230))
        val narrowOwner = paragraph(" ", listOf(picture.copy(image = source)))
        for ((original, content) in listOf(paintedTable to owner, table() to narrowOwner)) {
            val failure = assertThrows(PdfRenderException::class.java) { layout(listOf(opening, original, content)) }
            assertEquals("Images beside floating tables are not qualified", failure.message)
        }
        assertThrows(PdfRenderException::class.java) { layout(listOf(opening, table(), owner, paragraph("After picture"))) }
    }

    @Test
    fun `fixed pictures can overlap in explicit drawing order across paragraph owners`() {
        val back = PdfAnchoredImage(image(), 30f, 20f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 3))
        val front = PdfAnchoredImage(image(), 60f, 12f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 9))
        val first = paragraph("First", listOf(back))
        val second = paragraph("Second", listOf(front))
        val together = layout(listOf(paragraph("Owner", listOf(back, front)))).single().elements.filterIsInstance<PositionedImage>()
        val separated = layout(listOf(first, second)).single().elements.filterIsInstance<PositionedImage>()
        assertEquals(listOf(40f, 32f), together.map { it.top })
        assertEquals(listOf(40f, 46f), separated.map { it.top })
        assertEquals(listOf(3L, 9L), separated.map { it.drawingOrder?.stackingOrder })

        val duplicate = front.withDrawingOrder(back.drawingOrder)
        for (unqualified in listOf(duplicate, front.copy(wrap = PdfImageWrap.BOTH))) {
            val failure = assertThrows(PdfRenderException::class.java) {
                layout(listOf(first, paragraph("Second", listOf(unqualified))))
            }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        }
    }

    @Test
    fun `fixed foreground ornaments and an unwrapped backdrop follow the same body paragraph`() {
        val backdrop = PdfAnchoredImage(image(), 30f, 20f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 3))
        val owner = paragraph("Owner", listOf(backdrop)).copy(semantics = PdfBlockSemantics("owner"), spaceBefore = 4f)
        val outline = PdfFillPath(PdfPathPoint(0f, 0f), listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(20f, 0f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(20f, 30f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 30f))))
        val shapes = (listOf(10f, 20f)).mapIndexed { index, y ->
            PdfTextBox(40f, y, 20f, 30f, listOf(paragraph(" ")), padding = PdfMargins(0f, 0f, 0f, 0f),
                fill = PdfColor(200, 150, 15)).withBackgroundPath(outline).withAnchorParagraph("owner")
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 10L + index))
        }
        val before = paragraph("Before")
        val after = paragraph("After")
        val elements = layout(listOf(before) + shapes + listOf(owner, after)).single().elements
        assertEquals(58f, elements.filterIsInstance<PositionedImage>().single().top)
        assertEquals(listOf(44f, 54f), elements.filterIsInstance<PositionedBox>().map { it.top })
        assertEquals(layout(listOf(before, owner, after)).single().elements.filterIsInstance<PositionedText>(),
            elements.filterIsInstance<PositionedText>())
    }

    @Test
    fun `a fixed picture in unequal columns and a wrapped line after them keep their physical anchors`() {
        val anchor = PdfAnchoredImage(image(), 28f, -5f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 0))
        val first = paragraph("Left", listOf(anchor))
        val right = paragraph("Right").copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + paragraph("Right").runs)
        val line = PdfLineDrawing(35f, 10f, 150f, 10f, pageX = true).copy(paragraphWrap = PdfLineWrap(9f, 12f))
        val blank = paragraph(" ").copy(lines = listOf(line))
        val columns = PdfBodyColumns(2, 20f, firstWidth = 65f, endBlockIndex = 2)
        val blocks = listOf(first, right, blank, paragraph("Full-width"))
        val pageFlow = PdfFlow()
        val items = FlowLayouter.layout(PdfDocument(page, blocks, pageFlow), measurer, columnRegions = listOf(columns)).single().elements
        val picture = items.filterIsInstance<PositionedImage>().single()
        assertEquals(28f, picture.x)
        assertEquals(15f, picture.top)
        assertEquals(44f, items.filterIsInstance<PositionedStroke>().single().top)
        val engine = PdfEngine()
        fun render(blocks: List<PdfBlock>) = engine.render(PdfDocument(listOf(
            PdfPageSequence(page, blocks, pageFlow).withBodyColumns(columns),
        )), FoundationLetter.fonts())
        Loader.loadPDF(render(blocks)).use { pdf -> assertEquals(1, pdf.numberOfPages) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            render(listOf(first.copy(anchoredImages = listOf(anchor.copy(wrap = PdfImageWrap.TOP_BOTTOM)))) + blocks.drop(1))
        }.code)
    }

    @Test
    fun `fixed artwork in unequal columns follows the owning paragraph without reserving space`() {
        val flow = PdfFlow()
        val order = PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 4)
        val before = paragraph("Before")
        val right = paragraph("Right").let { it.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + it.runs) }
        val plainOwner = paragraph("Owner").copy(semantics = PdfBlockSemantics("column-owner"))
        val tail = paragraph("After")

        fun columns(blocks: List<PdfBlock>, returnsToWidth: Boolean) =
            PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 65f, endBlockIndex = blocks.lastIndex.takeIf { returnsToWidth })

        fun layout(blocks: List<PdfBlock>, returnsToWidth: Boolean) = FlowLayouter.layout(PdfDocument(page, blocks, flow), measurer,
            columnRegions = listOf(columns(blocks, returnsToWidth)))
            .single().elements

        val ordinary = listOf(before, paragraph("Left"), right, plainOwner, tail)
        for (returnsToWidth in listOf(false, true)) for (pair in listOf(false, true)) {
            val baseline = layout(ordinary, returnsToWidth).filterIsInstance<PositionedText>()
            val labelLine = paragraph("Label")
            val label = PdfTextBox(110f, if (pair) 20f else -5f, 35f, 16f, listOf(labelLine),
                rotation = if (pair) -90f else 0f, padding = PdfMargins(0f, 0f, 0f, 0f),
                fill = if (pair) null else PdfColor(0, 100, 200))
                .withAnchorParagraph("column-owner").withDrawingOrder(order)
            val picture = PdfAnchoredImage(image(), 105f, 38f, wrap = PdfImageWrap.NONE)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 3))
            val owner = plainOwner.copy(anchoredImages = if (pair) listOf(picture) else emptyList())
            val blocks = listOf(before, paragraph("Left"), right, label, owner, tail)
            val items = layout(blocks, returnsToWidth)
            assertEquals(baseline, items.filterIsInstance<PositionedText>())
            val box = items.filterIsInstance<PositionedBox>().single()
            assertEquals(110f, box.x, .001f)
            assertEquals(if (pair) 68f else 43f, box.top, .001f)
            assertEquals(order, box.box.drawingOrder)
            assertEquals(if (pair) listOf(86f) else emptyList(), items.filterIsInstance<PositionedImage>().map { it.top })
            val document = PdfDocument(listOf(PdfPageSequence(page, blocks, flow).withBodyColumns(columns(blocks, returnsToWidth))))
            Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { assertEquals(1, it.numberOfPages) }
        }
    }

    @Test
    fun `fixed page artwork and pictures follow the paragraph after returning from columns`() {
        val flow = PdfFlow()
        val foreground = PdfDrawingLayer.FOREGROUND
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val first = paragraph("Before")
        val left = paragraph("Left")
        val right = paragraph("Right").let { it.copy(runs = listOf(columnBreak) + it.runs) }
        val tail = paragraph("After").copy(semantics = PdfBlockSemantics("following"))
        val path = PdfFillPath(PdfPathPoint(0f, 0f), listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(45f, 0f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(45f, 20f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 20f)),
        ))
        val frame = PdfTextBox(20f, 155f, 45f, 20f, listOf(paragraph(" ")), PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = PdfColor(200, 180, 90))
            .withBackgroundPath(path).withDrawingOrder(PdfDrawingOrder(foreground, 3)).withAnchorParagraph("following")
        val pictures = listOf(20f, 90f).mapIndexed { index, x ->
            PdfAnchoredImage(image(), x, 20f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                .withDrawingOrder(PdfDrawingOrder(foreground, 4L + index))
        }
        val columns = PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 65f, endBlockIndex = 3)

        fun items(blocks: List<PdfBlock>) = FlowLayouter.layout(PdfDocument(page, blocks, flow), measurer, columnRegions = listOf(columns))
            .single().elements

        val prefix = listOf(first, left, right)
        val placed = items(prefix + frame + tail.copy(anchoredImages = pictures))
        assertEquals(items(prefix + tail).filterIsInstance<PositionedText>(), placed.filterIsInstance<PositionedText>())
        assertEquals(155f, placed.filterIsInstance<PositionedBox>().single().top)
        assertEquals(listOf(20f, 20f), placed.filterIsInstance<PositionedImage>().map { it.top })
    }

    @Test
    fun `a fixed group and pictures keep page and paragraph coordinates in terminal columns`() {
        val flow = PdfFlow()
        val foreground = PdfDrawingLayer.FOREGROUND
        val first = paragraph("Before")
        val owner = paragraph("Artwork").copy(semantics = PdfBlockSemantics("column-art"))
        val right = paragraph("Right").let { it.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + it.runs) }
        val path = PdfFillPath(PdfPathPoint(0f, 0f), listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(45f, 0f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(45f, 20f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 20f)),
        ))
        val box = PdfTextBox(20f, 155f, 45f, 20f, listOf(paragraph(" ")), PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = PdfColor(200, 180, 90))
            .withBackgroundPath(path).withDrawingOrder(PdfDrawingOrder(foreground, 3)).withAnchorParagraph("column-art")
        val images = listOf(
            PdfAnchoredImage(image(), 20f, 15f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                .withDrawingOrder(PdfDrawingOrder(foreground, 4)),
            PdfAnchoredImage(image(), 90f, 30f, PdfBoxAnchor.PARAGRAPH, PdfImageWrap.NONE)
                .withDrawingOrder(PdfDrawingOrder(foreground, 5)),
        )
        val columns = PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 65f)

        fun items(blocks: List<PdfBlock>) = FlowLayouter.layout(PdfDocument(page, blocks, flow), measurer, columnRegions = listOf(columns))
            .single().elements

        val placed = items(listOf(first, box, owner.copy(anchoredImages = images), right))
        assertEquals(items(listOf(first, owner, right)).filterIsInstance<PositionedText>(), placed.filterIsInstance<PositionedText>())
        assertEquals(155f, placed.filterIsInstance<PositionedBox>().single().top)
        assertEquals(listOf(15f, 64f), placed.filterIsInstance<PositionedImage>().map { it.top })
    }

    @Test
    fun `fixed pictures keep their paragraph origins in open-ended unequal columns`() {
        val back = PdfAnchoredImage(image(), 28f, 3f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 0))
        val front = PdfAnchoredImage(image(), 110f, 6f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 0))
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val columnStart = paragraph("Start").let { it.copy(runs = listOf(columnBreak) + it.runs) }
        val left = paragraph("Left", listOf(back))
        val right = paragraph("Right", listOf(front)).copy(spaceBefore = 4f)
        val columns = PdfBodyColumns(2, 20f, firstWidth = 65f)
        val flow = PdfFlow()
        val blocks = listOf(left, columnStart, right)
        val pictures = FlowLayouter.layout(PdfDocument(page, blocks, flow), measurer, columnRegions = listOf(columns))
            .single().elements.filterIsInstance<PositionedImage>()
        assertEquals(listOf(28f to 23f, 110f to 40f), pictures.map { it.x to it.top })
        assertEquals(listOf(back.drawingOrder, front.drawingOrder), pictures.map { it.drawingOrder })
        fun render(paragraphs: List<PdfParagraph>) = PdfEngine().render(
            PdfDocument(listOf(PdfPageSequence(page, paragraphs, flow).withBodyColumns(columns))),
            FoundationLetter.fonts(),
        )
        Loader.loadPDF(render(blocks)).use { assertEquals(1, it.numberOfPages) }
        val ownerWithBreak = right.copy(runs = listOf(columnBreak) + right.runs)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            render(listOf(left, ownerWithBreak))
        }.code)
    }

    @Test
    fun `an image may wrap after a line when its exclusion is already behind the body cursor`() {
        val wrappedLine = PdfLineDrawing(24f, 10f, 130f, 10f).copy(paragraphWrap = PdfLineWrap(9f, 12f))
        val format = PdfParagraphFormat(exactLineHeight = 8f)
        val lineOwner = paragraph(" ", format = format).copy(lines = listOf(wrappedLine))
        val anchor = PdfAnchoredImage(image(), 30f, 18f)
        val pictureOwner = paragraph("Image owner", listOf(anchor))
        val result = layout(listOf(lineOwner, paragraph("Clearance"), pictureOwner)).single()
        assertEquals(1, result.elements.filterIsInstance<PositionedStroke>().size)
        assertEquals(1, result.elements.filterIsInstance<PositionedImage>().size)
        val failure = assertThrows(PdfRenderException::class.java) {
            layout(listOf(lineOwner, pictureOwner))
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertEquals("Combining image and text-frame wrapping is not qualified", failure.message)
        val noClearance = pictureOwner.copy(anchoredImages = listOf(anchor.copy(top = 0f)))
        assertEquals("A picture after earlier wrapping must leave room above its wrap interval",
            assertThrows(PdfRenderException::class.java) {
                layout(listOf(lineOwner, paragraph("Clearance"), noClearance))
            }.message)
    }

    @Test fun `a low top and bottom picture can stay when the anchor text fits above it`() {
        val anchor = PdfAnchoredImage(image(), 20f, 100f)
        val owner = paragraph("owner", listOf(anchor))
        val result = layout(listOf(paragraph("before"), owner)).single()
        val picture = result.elements.filterIsInstance<PositionedImage>().single()
        assertEquals(134f, picture.top)
        assertTrue(result.elements.filterIsInstance<PositionedText>().last().baseline < picture.top)

        val offPage = PdfAnchoredImage(anchor.image, 20f, 108f)
        val moved = layout(listOf(paragraph("before"), owner.copy(anchoredImages = listOf(offPage))))
        assertEquals(2, moved.size)
        assertTrue(moved.first().elements.none { it is PositionedImage })
        assertEquals(128f, moved.last().elements.filterIsInstance<PositionedImage>().single().top)
    }

    @Test fun `unprinted centered RTL anchors preserve two wrapped images and following text`() {
        val anchors = listOf(PdfAnchoredImage(image(), 20f, 0f, wrap = PdfImageWrap.BOTH),
            PdfAnchoredImage(image(), 130f, 0f, wrap = PdfImageWrap.BOTH))
        val centered = PdfParagraphFormat(PdfAlignment.CENTER, exactLineHeight = 14f)
        val blank = paragraph(" ", anchors, centered)
        val following = paragraph("Reference text")
        val plain = layout(listOf(blank, following)).single()
        val rtl = blank.copy(format = centered.copy(textDirection = PdfTextDirection.RIGHT_TO_LEFT))
        val actual = layout(listOf(rtl, following)).single()
        val positions = { result: PageLayout -> result.elements.filterIsInstance<PositionedImage>().map { it.x to it.top } }
        val visible = { result: PageLayout -> result.elements.filterIsInstance<PositionedText>().filter { it.text.isNotBlank() } }
        assertEquals(2, positions(actual).size)
        assertEquals(positions(plain), positions(actual))
        assertEquals(visible(plain), visible(actual))
        val underlined = rtl.copy(runs = listOf(PdfTextRun(" ", style.copy(underline = true))))
        assertEquals("Right-to-left text beside a floating image is not qualified", assertThrows(PdfRenderException::class.java) {
            layout(listOf(underlined, following))
        }.message)
    }

    @Test fun `floating image flow reports the specific conflicting paragraph feature`() {
        val anchor = PdfAnchoredImage(image(), 20f, 0f)
        val text = PdfTextRun("anchor", style)
        val base = paragraph(text.text, listOf(anchor))
        val cases = listOf(
            base.copy(format = PdfParagraphFormat(keepWithNext = true)) to "Keep with next beside a floating image is not qualified",
            base.copy(format = PdfParagraphFormat(keepLines = true)) to "Keep lines together beside a floating image is not qualified",
            base.copy(format = PdfParagraphFormat(textDirection = PdfTextDirection.RIGHT_TO_LEFT)) to "Right-to-left text beside a floating image is not qualified",
            base.copy(runs = listOf(PdfLineBreak(style), text)) to "Explicit breaks beside a floating image are not qualified",
            base.copy(runs = listOf(PdfImageRun(image()), text)) to "Inline drawings beside a floating image are not qualified",
            base.copy(runs = listOf(PdfPageBreak(style), text)) to "Explicit breaks beside a floating image are not qualified",
            base.copy(runs = listOf(PdfHorizontalRuleRun(10f, PdfLineStroke()), text)) to "Inline drawings beside a floating image are not qualified",
            base.copy(runs = listOf(PdfNoteLabel(style), text)) to "Note calls or labels beside a floating image are not qualified",
            base.copy(runs = listOf(PdfNoteCall("call", "note", style), text)) to "Note calls or labels beside a floating image are not qualified",
            base.copy(runs = listOf(PdfPageNumber(style), text)) to "Page fields are supported only in page bands",
            base.copy(runs = listOf(PdfSequenceField("id", "example", style), text)) to "Field results beside a floating image are not qualified",
            base.copy(runs = listOf(PdfReferenceField("id", PdfReferenceKind.CURRENT_PAGE, style), text)) to
                "Field results beside a floating image are not qualified",
            base.copy(runs = listOf(PdfTab(style).withNavigation(PdfTextNavigation(link = PdfLink.Internal("target"))), text)) to
                "Tabs beside a floating image are not qualified",
        )
        for ((paragraph, message) in cases) {
            val error = assertThrows(PdfRenderException::class.java) { layout(listOf(paragraph)) }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
            assertEquals(message, error.message)
        }
    }

    @Test fun `floating exclusions report measured space above the anchor or below the body`() {
        val above = PdfAnchoredImage(image(), 20f, 27f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH)
        val below = PdfAnchoredImage(image(), 20f, 150f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH)
        val cases = listOf(
            above to "Wrapped image extends above its anchor paragraph; required=7.0 pt; available=0.0 pt",
            below to "Wrapped image exceeds the bottom of the body area; required=156.0 pt; available=146.0 pt",
        )
        for ((anchor, message) in cases) {
            val error = assertThrows(PdfRenderException::class.java) {
                layout(listOf(paragraph("before"), paragraph("anchor", listOf(anchor))))
            }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
            assertEquals(message, error.message)
        }
    }

    @Test fun `fixed square pictures can start in the owning paragraph's leading space`() {
        val preceding = paragraph("before")
        val square = PdfAnchoredImage(image(), 20f, 40f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH)
        val owner = paragraph("owner", listOf(square)).copy(spaceBefore = 20f)
        val saved = layout(listOf(preceding, owner)).single()
        val control = layout(listOf(preceding, owner.copy(anchoredImages = emptyList()))).single()
        val image = saved.elements.filterIsInstance<PositionedImage>().single()
        assertEquals(40f, image.top)
        val text = saved.elements.filterIsInstance<PositionedText>()
        val controlText = control.elements.filterIsInstance<PositionedText>()
        assertEquals(controlText.first(), text.first())
        assertEquals(controlText.last().baseline, text.last().baseline)
        assertEquals(70f, text.last().x)

        val tooEarly = PdfAnchoredImage(square.image, 20f, 33f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH)
        val failure = assertThrows(PdfRenderException::class.java) {
            layout(listOf(preceding, owner.copy(anchoredImages = listOf(tooEarly))))
        }
        assertEquals("Wrapped image extends above its anchor paragraph; required=21.0 pt; available=20.0 pt", failure.message)
    }

    @Test fun `an unwrapped image leaves visible tab stops and tab-only anchor spacing unchanged`() {
        val format = PdfParagraphFormat(exactLineHeight = 14f, tabs = PdfTabSettings(listOf(PdfTabStop(90f, PdfTabAlignment.RIGHT))))
        val runSets = listOf(listOf(PdfTextRun("Label", style), PdfTab(style), PdfTextRun("Tail", style)), listOf(PdfTab(style)))
        val image = PdfAnchoredImage(image(), 20f, 0f, wrap = PdfImageWrap.NONE)
        for (runs in runSets) {
            val host = paragraph("unused", format = format).copy(runs = runs)
            val following = paragraph("Following line")
            val control = layout(listOf(host, following)).single().elements.filterIsInstance<PositionedText>()
            val actual = layout(listOf(host.copy(anchoredImages = listOf(image)), following)).single().elements
            assertEquals(control, actual.filterIsInstance<PositionedText>())
            val anchored = actual.filterIsInstance<PositionedImage>().single()
            assertEquals(20f, anchored.x)
            assertEquals(20f, anchored.top)
        }
    }

    @Test fun `an active side exclusion still rejects a tab in a narrowed line`() {
        val image = PdfAnchoredImage(image(), 20f, 0f, wrap = PdfImageWrap.RIGHT)
        val host = paragraph("unused", listOf(image)).copy(runs = listOf(PdfTab(style), PdfTextRun("Label", style)))
        val error = assertThrows(PdfRenderException::class.java) { layout(listOf(host)) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        assertEquals("Tab stops in a narrowed line beside a floating image are not qualified", error.message)
    }

    @Test fun `a right-side image keeps an ordinary list marker and the suffix tab in the left region`() {
        fun anchoredAt(left: Float) = paragraph("Owner", listOf(PdfAnchoredImage(image(), left, 0f, wrap = PdfImageWrap.BOTH)))
        val ordinary = paragraph("list words one two three four five six seven eight nine", format =
            PdfParagraphFormat(leftIndent = 16f, firstLineIndent = -8f, exactLineHeight = 14f))
        val list = ordinary.copy(listLabel = PdfListLabel(PdfListValue("list", 0, 1, "1."), style, tabStop = 24f))
        val actual = layout(listOf(anchoredAt(130f), list)).single().elements.filterIsInstance<PositionedText>()
        val marker = actual.single { it.text == "1." }
        val firstText = actual.single { it.text == "list" }
        assertEquals(28f, marker.x)
        assertEquals(44f, firstText.x)
        assertEquals(marker.baseline, firstText.baseline)
        assertTrue(actual.count { it.baseline > marker.baseline } > 0)
        val error = assertThrows(PdfRenderException::class.java) { layout(listOf(anchoredAt(20f), list)) }
        assertEquals("List label or suffix tab is outside the initial text region beside a floating image", error.message)
    }

    @Test fun `a small wrap clearance before an anchor keeps previous text and the frame position`() {
        val owner = paragraph("Body words").copy(semantics = PdfBlockSemantics("owner"))
        fun placed(clearance: Float): List<PositionedElement> {
            val frame = PdfTextBox(130f, 2.7f, 50f, 40f, listOf(paragraph("Caption")),
                padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH)
                .withWrapPadding(PdfMargins(clearance, 0f, 0f, 0f)).withAnchorParagraph("owner")
            return layout(listOf(paragraph("Prior"), frame, owner)).single().elements
        }
        val expected = placed(2.7f)
        val actual = placed(3.6f)
        assertEquals(expected.filterIsInstance<PositionedText>(), actual.filterIsInstance<PositionedText>())
        assertEquals(expected.filterIsInstance<PositionedBox>().single().top,
            actual.filterIsInstance<PositionedBox>().single().top)
        val excessive = assertThrows(PdfRenderException::class.java) { placed(4f) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, excessive.code)
        assertTrue(excessive.message.orEmpty().contains("extends above its anchor paragraph"))
    }

    @Test fun `empty closing paragraphs do not fill a fixed wrapped text box`() {
        val owner = paragraph("Ordinary body text").copy(semantics = PdfBlockSemantics("owner"))
        fun frame(contents: List<PdfParagraph>, vertical: PdfVerticalAlignment = PdfVerticalAlignment.TOP) =
            PdfTextBox(125f, 0f, 55f, 28f, contents, padding = PdfMargins(2f, 2f, 2f, 2f),
                wrap = PdfBoxWrap.BOTH, verticalAlignment = vertical).withAnchorParagraph("owner")
        fun placed(box: PdfTextBox) = layout(listOf(box, owner)).single()
            .elements.filterIsInstance<PositionedBox>().single()
        val caption = paragraph("Caption")
        val expected = placed(frame(listOf(caption)))
        val withTail = placed(frame(listOf(caption, paragraph(" "), paragraph(" "))))
        assertEquals(expected.elements, withTail.elements)
        assertEquals(expected.contentHeight, withTail.contentHeight)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            placed(frame(listOf(caption, paragraph(" "), paragraph("Visible"))))
        }.code)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            placed(frame(listOf(caption, paragraph(" "), paragraph(" ")), PdfVerticalAlignment.CENTER))
        }.code)
    }

    @Test fun `paragraph shading follows the text region beside and below a drawing`() {
        val color = PdfColor(128, 196, 254)
        val text = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen"
        val image = PdfAnchoredImage(image(), 130f, 0f, wrap = PdfImageWrap.BOTH)
        val owner = paragraph(text, listOf(image)).withBackground(color)
        val elements = layout(listOf(owner)).single().elements
        val shading = elements.filterIsInstance<PositionedRectangle>()
        assertTrue(shading.size > 3)
        assertTrue(shading.all { it.fill == color && it.x == 18.5f })
        assertEquals(listOf(131.5f, 131.5f, 131.5f), shading.take(3).map { it.x + it.width })
        assertTrue(shading.drop(3).all { it.x + it.width == 181.5f })
        val unshaded = layout(listOf(owner.withBackground(null))).single().elements
        assertEquals(unshaded.filterIsInstance<PositionedText>(), elements.filterIsInstance<PositionedText>())
    }

    @Test fun `a word skips an unusably narrow wrapped region before entering the next line`() {
        val text = "Visible after the drawing"
        val source = image()
        fun positions(gap: Float, content: String = text): List<PositionedText> {
            val picture = source.withPlacement(160f - gap, 40f, source.crop)
            val host = paragraph(content, listOf(PdfAnchoredImage(picture, 20f + gap, 0f, wrap = PdfImageWrap.BOTH)))
            return layout(listOf(host)).single().elements.filterIsInstance<PositionedText>()
        }
        assertEquals(positions(0f), positions(3.675f))
        assertEquals(positions(0f, "i"), positions(3.675f, "i"))
        val narrow = positions(31.775f, "Background")
        assertEquals(listOf("Backgr", "ound"), narrow.map { it.text })
        assertEquals(listOf(20f, 20f), narrow.map { it.x })
        assertTrue(narrow[1].baseline > narrow[0].baseline)
        val wider = positions(90f, "Background")
        assertEquals(listOf("Background"), wider.map { it.text })
        val label = positions(21f, "AB12.")
        assertEquals(listOf("AB12", "."), label.map { it.text })
        assertTrue(label[1].baseline > label[0].baseline)
    }

    @Test fun `a frame contour releases the unused lower part of its right-side exclusion`() {
        val owner = paragraph("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty")
            .copy(semantics = PdfBlockSemantics("owner"))
        val frame = PdfTextBox(130f, 0f, 50f, 40f, listOf(paragraph("Frame")),
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")
        fun thirdLineEnd(box: PdfTextBox): Float = layout(listOf(paragraph("Before"), box, owner)).single().elements
            .filterIsInstance<PositionedText>().filter { it.logicalOwner == "owner" }.groupBy { it.baseline }
            .values.elementAt(2).maxOf { it.x + it.text.length * 5f }
        assertTrue(thirdLineEnd(frame) <= 130f)
        assertTrue(thirdLineEnd(frame.withWrapInsets(PdfRectangularWrapInsets(0f, 0f, .5f, 0f))) > 130f)
    }

    @Test fun `nonoverlapping fixed artwork can share a leading empty paragraph`() {
        val picture = PdfAnchoredImage(image(), 20f, 0f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH)
            .withWrapInsets(PdfMargins(20f, 0f, 8f, 0f)).withWrapLimitedToEmptyHost(true)
        val owner = paragraph(" ", listOf(picture)).copy(semantics = PdfBlockSemantics("owner"))

        fun frame(top: Float) = PdfTextBox(20f, top, 60f, 55f, listOf(paragraph("Caption")), PdfBoxAnchor.PAGE,
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")

        val placed = layout(listOf(frame(48f), owner, paragraph("Text below the image"))).single().elements
        assertEquals(0f, placed.filterIsInstance<PositionedImage>().single().top)
        assertEquals(48f, placed.filterIsInstance<PositionedBox>().single().top)
        val overlap = assertThrows(PdfRenderException::class.java) { layout(listOf(frame(25f), owner)) }
        assertEquals("A side-wrapped frame overlaps a floating object", overlap.message)
    }

    @Test fun `a separated caption and picture can both flow beside an ordinary numbered item`() {
        val host = paragraph("Owner", listOf(PdfAnchoredImage(image(), 130f, 0f, wrap = PdfImageWrap.BOTH)))
        val item = paragraph("List words", format = PdfParagraphFormat(leftIndent = 24f, firstLineIndent = -16f, exactLineHeight = 14f))
            .copy(listLabel = PdfListLabel(PdfListValue("list", 0, 1, "1."), style, tabStop = 24f),
                semantics = PdfBlockSemantics("item"))
        fun frame(top: Float) = PdfTextBox(130f, top, 45f, 26f, listOf(paragraph("Caption")),
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH)
            .withWrapPadding(PdfMargins(0f, 6f, 0f, 4f)).withAnchorParagraph("item")
        val accepted = layout(listOf(host, frame(35f), item)).single().elements
        assertEquals(1, accepted.count { it is PositionedImage })
        assertEquals(1, accepted.count { it is PositionedBox })
        assertEquals(28f, accepted.filterIsInstance<PositionedText>().single { it.text == "1." }.x)
        val error = assertThrows(PdfRenderException::class.java) { layout(listOf(host, frame(0f), item)) }
        assertEquals("A side-wrapped frame overlaps a floating object", error.message)
    }

    @Test fun `two side frames reserve both edges of their owning paragraph`() {
        fun frame(left: Float) = PdfTextBox(left, 0f, 50f, 40f, listOf(paragraph("Frame")),
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH)
            .withWrapPadding(PdfMargins(0f, 3f, 0f, 3f)).withAnchorParagraph("owner")
        val owner = paragraph("one two three four five six seven eight nine ten eleven twelve")
            .copy(semantics = PdfBlockSemantics("owner"))
        val result = layout(listOf(frame(20f), frame(130f), owner)).single().elements
        assertEquals(2, result.count { it is PositionedBox })
        val text = result.filterIsInstance<PositionedText>().filter { it.logicalOwner == "owner" }
        val firstLine = text.filter { it.baseline == text.first().baseline }
        assertTrue(firstLine.all { it.x >= 73f && it.x + it.text.length * 5f <= 127f })
        val overlap = assertThrows(PdfRenderException::class.java) { layout(listOf(frame(100f), frame(130f), owner)) }
        assertEquals("A side-wrapped frame overlaps a floating object", overlap.message)
    }

    @Test fun `transparent page frames retain overlapping contours when their printed text is separate`() {
        fun frame(id: String, top: Float, color: PdfColor? = null) =
            PdfTextBox(20f, top, 65f, 60f, listOf(paragraph("Caption")), PdfBoxAnchor.PAGE,
                fill = color, wrap = PdfBoxWrap.BOTH).withAnchorParagraph(id)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, if (id == "first") 0 else 1))
        fun document(top: Float, fill: PdfColor? = null) = listOf(
            frame("first", 40f), paragraph("First owner").copy(semantics = PdfBlockSemantics("first")),
            frame("second", top, fill), paragraph("Second owner").copy(semantics = PdfBlockSemantics("second")),
            paragraph("Following text flows around the contours"),
        )

        val result = layout(document(62f)).single().elements
        assertEquals(listOf(40f, 62f), result.filterIsInstance<PositionedBox>().map { it.top })
        val text = result.filterIsInstance<PositionedText>().filter { it.baseline > 45f }
        assertTrue(text.isNotEmpty())
        assertTrue(text.filter { it.baseline <= 102f }.all { it.x >= 85f })
        for (invalid in listOf(document(44f), document(62f, PdfColor(255, 255, 255)))) {
            val overlap = assertThrows(PdfRenderException::class.java) { layout(invalid) }
            assertEquals("A side-wrapped frame overlaps a floating object", overlap.message)
        }
    }

    @Test fun `decorated captions do not qualify for overlapping transparent frame contours`() {
        fun frame(id: String, top: Float, text: PdfParagraph) =
            PdfTextBox(20f, top, 65f, 60f, listOf(text), PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.BOTH)
                .withAnchorParagraph(id).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, if (id == "first") 0 else 1))
        val ordinary = paragraph("Caption")
        for (paint in listOf(
            style.copy(underline = true),
            style.withStrikethrough(true),
            style.withSyntheticBold(true),
            style.withBackground(PdfColor(240, 240, 240)),
        )) {
            val painted = ordinary.copy(runs = listOf(PdfTextRun("Caption", paint)))
            for ((first, second) in listOf(ordinary to painted, painted to ordinary)) {
                val blocks = listOf(
                    frame("first", 40f, first), paragraph("First").copy(semantics = PdfBlockSemantics("first")),
                    frame("second", 62f, second), paragraph("Second").copy(semantics = PdfBlockSemantics("second")),
                )
                val overlap = assertThrows(PdfRenderException::class.java) { layout(blocks) }
                assertEquals("A side-wrapped frame overlaps a floating object", overlap.message)
            }
        }
    }

    @Test fun `a keep group starts together when a full width picture closes the preceding page`() {
        fun host(width: Float) = paragraph("Cover", listOf(
            PdfAnchoredImage(PdfImage(image().bytes(), width, 134f), 20f, 46f, PdfBoxAnchor.PAGE, PdfImageWrap.BOTH),
        ))
        val group = listOf(
            paragraph("Title", format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true)).copy(spaceBefore = 8f),
            paragraph("First detail", format = PdfParagraphFormat(exactLineHeight = 14f, keepLines = true)),
        )
        val result = layout(listOf(host(160f)) + group)
        assertEquals(2, result.size)
        assertEquals(listOf("Cover"), result.first().elements.filterIsInstance<PositionedText>().map { it.text })
        val text = result.last().elements.filterIsInstance<PositionedText>()
        assertEquals("TitleFirst detail", text.joinToString("") { it.text })
        val ordinaryBaseline = layout(listOf(paragraph("Title"))).single().elements.filterIsInstance<PositionedText>().single().baseline
        assertEquals(ordinaryBaseline, text.first().baseline)
        val unsupported = assertThrows(PdfRenderException::class.java) { layout(listOf(host(140f)) + group) }
        assertEquals("Keep with next beside a floating image is not qualified", unsupported.message)
    }

    @Test fun `body text wraps between a fixed side table and a separate anchored frame`() {
        val table = PdfTable(listOf(60f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Table")))),
            minimumHeight = 38f)), border = null, leftIndent = 100f)
            .withTextRelativeTopOffset(12f).withSideAnchorClearance(5f)
        fun frame(left: Float) = PdfTextBox(left, 0f, 50f, 40f, listOf(paragraph("Frame")),
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH)
            .withWrapPadding(PdfMargins(0f, 3f, 0f, 3f)).withAnchorParagraph("owner")
        val owner = paragraph("one two three four five six seven eight nine ten eleven twelve")
            .copy(semantics = PdfBlockSemantics("owner"))
        val result = layout(listOf(table, frame(20f), owner)).single().elements.filterIsInstance<PositionedText>()
        val corridor = result.filter { it.logicalOwner == "owner" && it.baseline in 41f..60f }
        assertTrue(corridor.isNotEmpty())
        assertTrue(corridor.all { it.x >= 73f && it.x + it.text.length * 5f <= 115f })
        val overlap = assertThrows(PdfRenderException::class.java) { layout(listOf(table, frame(90f), owner)) }
        assertEquals("A side-wrapped frame overlaps a floating table", overlap.message)
    }

    @Test fun `a text-relative table checks the actual page for earlier artwork`() {
        val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Table")))))))
            .withTextRelativeTopOffset(2f, true)
        val picture = PdfAnchoredImage(image(), 30f, 20f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
        val line = PdfLineDrawing(25f, 39f, 130f, 39f, pageX = true, pageY = true)
        val pictureOwner = paragraph("Picture", listOf(picture))
        val lineOwner = paragraph("Line").copy(lines = listOf(line))
        for (owner in listOf(pictureOwner, lineOwner)) {
            val overlap = assertThrows(PdfRenderException::class.java) { layout(listOf(owner, table)) }
            assertEquals("Overlapping floating body objects are not qualified", overlap.message)
            val nextPage = paragraph("Next page", format = PdfParagraphFormat(exactLineHeight = 14f, pageBreakBefore = true))
            val result = layout(listOf(owner, nextPage, table))
            assertEquals(2, result.size)
            assertTrue(result.last().elements.filterIsInstance<PositionedText>().any { it.text == "Table" })
        }
        val below = paragraph("Picture", listOf(picture.copy(top = 110f)))
        assertEquals(1, layout(listOf(below, table)).size)
    }

    @Test fun `paired side frames retain page and paragraph coordinates independently`() {
        val fixed = PdfTextBox(20f, 50f, 50f, 38f, listOf(paragraph("Fixed")), anchor = PdfBoxAnchor.PAGE,
            wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")
        val relative = PdfTextBox(130f, 14f, 50f, 38f, listOf(paragraph("Right")),
            wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")
        val owner = paragraph("one two three four five six seven eight nine ten twelve")
            .copy(semantics = PdfBlockSemantics("owner"))
        for (prefix in listOf(emptyList(), listOf(paragraph("Earlier")))) {
            val boxes = layout(prefix + listOf(fixed, relative, owner)).single().elements.filterIsInstance<PositionedBox>()
            assertEquals(50f, boxes.single { it.box.anchor == PdfBoxAnchor.PAGE }.top, .001f)
            assertEquals(34f + 14f * prefix.size, boxes.single { it.box.anchor == PdfBoxAnchor.PARAGRAPH }.top, .001f)
        }
    }

    @Test fun `a single inline picture retains its full line above a side frame`() {
        val owner = PdfParagraph(listOf(PdfImageRun(image())), 0f, 0f,
            PdfParagraphFormat(PdfAlignment.CENTER, exactLineHeight = 52f), semantics = PdfBlockSemantics("owner"))
        fun frame(left: Float, top: Float) = PdfTextBox(left, top, 50f, 38f, listOf(paragraph("Frame")),
            wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")
        val standard = layout(listOf(owner)).single().elements.filterIsInstance<PositionedImage>().single()
        val wrapped = layout(listOf(frame(20f, 15f), frame(90f, 49f), owner)).single().elements.filterIsInstance<PositionedImage>().single()
        assertEquals(standard, wrapped)
        val overlap = assertThrows(PdfRenderException::class.java) { layout(listOf(frame(90f, 15f), owner)) }
        assertEquals("An inline picture must clear its owning paragraph's side frames", overlap.message)
    }

    @Test fun `standalone picture spacing adds text leading without stretching the image line`() {
        val picture = PdfParagraph(listOf(PdfImageRun(image())), 0f, 0f,
            PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(1.5f)))
        val following = paragraph("Following")
        val original = layout(listOf(picture, following)).single().elements
        val styled = layout(listOf(picture.withPictureSpacingStyle(style), following)).single().elements
        assertEquals(original.filterIsInstance<PositionedImage>(), styled.filterIsInstance<PositionedImage>())
        assertEquals(15f, original.filterIsInstance<PositionedText>().single().baseline -
            styled.filterIsInstance<PositionedText>().single().baseline, .001f)
    }

    @Test fun `tight side flow uses a continuation region only for words that fit`() {
        fun positioned(text: String, rightClearance: Float): List<PositionedText> {
            val frame = PdfTextBox(128f, 0f, 45f, 32f, listOf(paragraph("Frame")),
                padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH)
                .withWrapPadding(PdfMargins(0f, rightClearance, 0f, 4f)).withAnchorParagraph("owner")
            val owner = paragraph(text).copy(semantics = PdfBlockSemantics("owner"))
            return layout(listOf(frame, owner)).single().elements.filterIsInstance<PositionedText>()
        }
        val words = "alpha gamma delta ".repeat(12).trimEnd()
        assertEquals(positioned(words, 7f), positioned(words, 0f))
        val short = positioned("i ".repeat(41).trimEnd(), 0f)
        assertTrue(short.any { it.text == "i" && it.x == 173f })
        assertFalse(positioned("i ".repeat(41).trimEnd(), 7f).any { it.text == "i" && it.x == 173f })
    }

    @Test fun `physical page anchors retain position while their paragraph paginates`() {
        val pages = layout(List(4) { paragraph("before") } + paragraph("anchored", listOf(PdfAnchoredImage(image(), 100f, 25f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE))))
        val placed = pages.single().elements.filterIsInstance<PositionedImage>().single()
        assertEquals(100f, placed.x); assertEquals(25f, placed.top)
    }

    @Test fun `two sided wrapping uses both regions on the same physical line and retains logical word order`() {
        val text = "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen"
        val pages = layout(listOf(paragraph(text, listOf(PdfAnchoredImage(image(), 75f, 0f, wrap = PdfImageWrap.BOTH)))))
        val texts = pages.single().elements.filterIsInstance<PositionedText>()
        val first = texts.filter { it.baseline == texts.first().baseline }
        assertTrue(first.any { it.x == 20f })
        assertTrue(first.any { it.x == 125f })
        assertEquals(text.split(' '), texts.flatMap { it.text.split(' ').filter(String::isNotEmpty) })
    }

    @Test fun `shared render instances keep exclusions and crop resources isolated across concurrent requests`() {
        val engine = PdfEngine()
        val fonts = FoundationLetter.fonts()
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val jobs = (1..8).map { index -> executor.submit<String> {
                val doc = PdfDocument(page, listOf(paragraph("private document $index", listOf(PdfAnchoredImage(image(), 20f, 0f)))), PdfFlow())
                Loader.loadPDF(engine.render(doc, fonts)).use { PDFTextStripper().getText(it) }
            } }
            jobs.forEachIndexed { index, job -> assertEquals("private document ${index + 1}", job.get(30, java.util.concurrent.TimeUnit.SECONDS).trim()) }
        } finally { executor.shutdownNow() }
    }

    @Test fun `multiple disjoint images constrain the common region while overlapping image layers reject`() {
        val left = PdfAnchoredImage(image(), 20f, 0f, wrap = PdfImageWrap.RIGHT)
        val right = PdfAnchoredImage(image(), 130f, 0f, wrap = PdfImageWrap.LEFT)
        val layouts = layout(listOf(paragraph("one two three four five six seven eight nine ten eleven twelve", listOf(left, right))))
        val text = layouts.single().elements.filterIsInstance<PositionedText>()
        assertEquals(2, layouts.single().elements.filterIsInstance<PositionedImage>().size)
        assertTrue(text.filter { it.baseline < 60f }.all { it.x >= 70f && it.x + it.text.length * 5 <= 130.001f })
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            layout(listOf(paragraph("overlap", listOf(left, left))))
        }.code)
    }

    @Test fun `crop clips the decoded image to its declared physical rectangle and preserves real PDF text`() {
        val doc = PdfDocument(page, listOf(paragraph("crop proof", listOf(PdfAnchoredImage(image(PdfImageCrop(left = .5f)), 20f, 0f, wrap = PdfImageWrap.NONE)))), PdfFlow())
        Loader.loadPDF(PdfEngine().render(doc, FoundationLetter.fonts())).use { pdf ->
            assertTrue(PDFTextStripper().getText(pdf).contains("crop proof"))
            val pixels = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertEquals(Color.BLUE.rgb, pixels.getRGB(25, 25))
            assertEquals(Color.BLUE.rgb, pixels.getRGB(65, 55))
            for (y in 22 until 58) for (x in 22 until 68)
                assertEquals(Color.BLUE.rgb, pixels.getRGB(x, y), "Opaque foreground crop must cover underlying text at $x,$y")
            assertEquals(Color.WHITE.rgb, pixels.getRGB(15, 25))
            assertEquals(Color.WHITE.rgb, pixels.getRGB(75, 25))
        }
    }

    @Test
    fun `an unwrapped paragraph picture clips at the top edge without moving its text`() {
        fun anchor(top: Float, wrap: PdfImageWrap = PdfImageWrap.NONE) =
            PdfAnchoredImage(image(), 90f, top, wrap = wrap)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND))
        val expectedText = layout(listOf(paragraph("ordinary text"))).single().elements.filterIsInstance<PositionedText>()
        val laidOut = layout(listOf(paragraph("ordinary text", listOf(anchor(-30f))))).single()
        assertEquals(expectedText, laidOut.elements.filterIsInstance<PositionedText>())
        val visible = laidOut.elements.filterIsInstance<PositionedImage>().single()
        assertEquals(90f, visible.x)
        assertEquals(0f, visible.top)
        assertEquals(50f, visible.image.width)
        assertEquals(30f, visible.image.height)
        assertEquals(PdfImageCrop(top = .25f), visible.image.crop)
        for (outside in listOf(anchor(-70f), anchor(-30f, PdfImageWrap.TOP_BOTTOM))) {
            val failure = assertThrows(PdfRenderException::class.java) { layout(listOf(paragraph("overflow", listOf(outside)))) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        }
    }

    @Test fun `invalid geometry budgets and unsupported combinations cannot silently discard anchored content`() {
        for (crop in listOf({ PdfImageCrop(left = Float.NaN) }, { PdfImageCrop(left = .8f, right = .2f) }, { PdfImageCrop(top = -1f) }))
            assertThrows(IllegalArgumentException::class.java) { crop() }
        assertThrows(IllegalArgumentException::class.java) { PdfAnchoredImage(image(), -1f, 0f) }
        assertThrows(IllegalArgumentException::class.java) { paragraph("too many", List(9) { PdfAnchoredImage(image(), 20f, 0f) }) }
        for (anchor in listOf(PdfAnchoredImage(image(), 180f, 0f), PdfAnchoredImage(image(), 20f, 170f),
            PdfAnchoredImage(image(), 20f, 0f, distances = PdfMargins(10f, 0f, 0f, 0f))))
            assertThrows(PdfRenderException::class.java) { layout(listOf(paragraph("overflow", listOf(anchor)))) }
        val p = paragraph("unsupported keep", listOf(PdfAnchoredImage(image(), 20f, 0f)), PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { layout(listOf(p)) }.code)
        val rtl = paragraph("אבגד 123", listOf(PdfAnchoredImage(image(), 20f, 0f)), PdfParagraphFormat(exactLineHeight = 14f, textDirection = PdfTextDirection.RIGHT_TO_LEFT))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { layout(listOf(rtl)) }.code)
        assertThrows(PdfRenderException::class.java) { PageLayouter.layout(PdfDocument(page, listOf(p)), measurer) }
        val cell = PdfTableCell(listOf(paragraph("band anchor", listOf(PdfAnchoredImage(image(), 20f, 0f)))))
        val band = PdfPageBand(0f, 20f, listOf(PdfTable(listOf(160f), listOf(PdfTableRow(listOf(cell))))))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            val policy = PdfFlow(header = band)
            val layouts = FlowLayouter.layout(PdfDocument(page, listOf(paragraph("body")), policy), measurer)
            FlowLayouter.decorate(layouts, policy, 1, 1, measurer)
        }.code)
        assertThrows(PdfRenderException::class.java) { layout(List(9) { paragraph("before") } + paragraph("over budget", listOf(PdfAnchoredImage(image(), 20f, 0f))), 1) }
    }

    @Test
    fun `negative source insets reveal the bounded margin and keep the same image rectangle`() {
        val bitmap = image(PdfImageCrop(top = -.2f, bottom = .1f))
        val anchored = PdfAnchoredImage(bitmap, 20f, 0f, wrap = PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND))
        val block = paragraph("proof", listOf(anchored))
        val placement = layout(listOf(block)).single().elements.filterIsInstance<PositionedImage>().single()
        assertEquals(20f, placement.top)
        assertEquals(40f, placement.image.height)
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(block), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            val pixels = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertEquals(Color.WHITE.rgb, pixels.getRGB(65, 22))
            assertEquals(Color.RED.rgb, pixels.getRGB(25, 42))
            assertEquals(Color.BLUE.rgb, pixels.getRGB(65, 42))
            assertEquals(Color.WHITE.rgb, pixels.getRGB(65, 63))
        }
        assertThrows(IllegalArgumentException::class.java) { PdfImageCrop(top = -.2501f) }
    }

    @Test
    fun `a leading inline picture shares a text baseline without consuming the text descent`() {
        val sameLine = PdfParagraph(listOf(PdfImageRun(image()), PdfTextRun("Label", style)), spaceAfter = 0f,
            format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        val first = layout(listOf(sameLine, paragraph("Below"))).single()
        val image = first.elements.filterIsInstance<PositionedImage>().single()
        val label = first.elements.filterIsInstance<PositionedText>().single { it.text == "Label" }
        val next = first.elements.filterIsInstance<PositionedText>().single { it.text == "Below" }
        assertEquals(20f, image.top)
        assertEquals(70f, label.x)
        assertEquals(60f, label.baseline)
        assertEquals(73.2f, next.baseline, .001f)

        val spaced = sameLine.copy(format = sameLine.format.copy(alignment = PdfAlignment.JUSTIFY,
            automaticLineSpacing = PdfAutomaticLineSpacing(1.5f)))
        val spacedLine = layout(listOf(spaced, paragraph("Below"))).single().elements
        assertEquals(image.top, spacedLine.filterIsInstance<PositionedImage>().single().top)
        val spacedText = spacedLine.filterIsInstance<PositionedText>().associateBy { it.text }
        assertEquals(label.baseline, spacedText.getValue("Label").baseline)
        assertEquals(next.baseline + 5f, spacedText.getValue("Below").baseline, .001f)
    }

    @Test
    fun `an inline picture between plain text runs keeps the word positions and line advance`() {
        val sameLine = PdfParagraph(listOf(PdfTextRun("Left", style), PdfImageRun(image()), PdfTextRun("Right", style)),
            spaceAfter = 0f, format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        val placed = layout(listOf(sameLine, paragraph("Below"))).single()
        val picture = placed.elements.filterIsInstance<PositionedImage>().single()
        val texts = placed.elements.filterIsInstance<PositionedText>().associateBy { it.text }
        assertEquals(40f, picture.x)
        assertEquals(20f, picture.top)
        assertEquals(60f, texts.getValue("Left").baseline)
        assertEquals(60f, texts.getValue("Right").baseline)
        assertEquals(90f, texts.getValue("Right").x)
        assertEquals(73.2f, texts.getValue("Below").baseline, .001f)
    }
    @Test
    fun `a tabbed picture uses the font line only for its additional paragraph leading`() {
        fun place(multiplier: Float): Pair<PositionedImage, Float> {
            val block = PdfParagraph(listOf(PdfTab(style), PdfImageRun(image())), spaceAfter = 0f,
                format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(multiplier)))
            val placed = layout(listOf(block, paragraph("After"))).single().elements
            return placed.filterIsInstance<PositionedImage>().single() to
                placed.filterIsInstance<PositionedText>().single { it.text == "After" }.baseline
        }

        val (ordinary, y) = place(1f)
        val (spaced, offset) = place(1.15f)
        assertEquals(ordinary.x, spaced.x)
        assertEquals(ordinary.top, spaced.top)
        assertEquals(1.5f, offset - y, .001f)
    }

}
