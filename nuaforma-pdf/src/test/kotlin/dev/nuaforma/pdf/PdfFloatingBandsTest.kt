package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.BoxLayouter
import dev.nuaforma.pdf.internal.FlowLayouter
import dev.nuaforma.pdf.internal.PositionedImage
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfFloatingBandsTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(240f, 220f, PdfMargins(40f, 20f, 40f, 20f))

    private fun p(text: String) = PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))

    private fun image(top: Float = 12f, wrap: PdfImageWrap = PdfImageWrap.NONE) = PdfAnchoredImage(
        PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 12f), 180f, top, PdfBoxAnchor.PAGE, wrap)

    private fun document(id: String): PdfDocument {
        val header = PdfPageBand(8f, 80f, listOf(p("HEADER-$id").copy(anchoredImages = listOf(image())))).withContentReservation()
        val footerText = PdfParagraph(listOf(PdfTextRun("FOOTER-$id ", style), PdfPageNumber(style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val boxText = PdfParagraph(listOf(PdfTextRun("BOX-$id ", style), PdfPageNumber(style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val frame = PdfTextBox(110f, 185f, 65f, 20f, listOf(boxText), PdfBoxAnchor.PAGE, padding = PdfMargins(0f, 0f, 0f, 0f))
        val footer = PdfPageBand(8f, 80f, listOf(frame, footerText.copy(anchoredImages = listOf(image(190f))))).withContentReservation()
        return PdfDocument(page, List(24) { p("Body-$id-${it + 1}") }, PdfFlow(header, footer))
    }

    @Test
    fun `floating images and frames repeat with resolved page fields and stay request local`() {
        val pool = Executors.newFixedThreadPool(2)
        val engine = PdfEngine()
        try {
            val jobs = listOf("A", "B").map { id -> pool.submit {
                Loader.loadPDF(engine.render(document(id), FoundationLetter.fonts())).use { pdf ->
                    assertTrue(pdf.numberOfPages > 1)
                    for (index in 0 until pdf.numberOfPages) {
                        val text = PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }.getText(pdf)
                        assertTrue(text.contains("HEADER-$id"))
                        assertTrue(text.contains("FOOTER-$id ${index + 1}"))
                        assertTrue(text.contains("BOX-$id ${index + 1}"))
                        assertFalse(text.contains("HEADER-${if (id == "A") "B" else "A"}"))
                    }
                }
            } }
            jobs.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS)) }
    }

    @Test
    fun `unqualified wrapping overlap and physical overflow fail without an output`() {
        for (anchors in listOf(listOf(image(230f)), listOf(image(wrap = PdfImageWrap.BOTH)), listOf(image(), image()))) {
            val header = PdfPageBand(8f, 80f, listOf(p("Header").copy(anchoredImages = anchors))).withContentReservation()
            assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, listOf(p("Body")), PdfFlow(header)), FoundationLetter.fonts()) }
        }
    }

    @Test
    fun `fixed side frames fit painted text independently of their final leading and spacing`() {
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        fun frame(height: Float) = PdfTextBox(20f, 0f, 70f, height, listOf(p("Frame").copy(spaceAfter = 8f)),
            padding = PdfMargins(2f, 2f, 2f, 2f), wrap = PdfBoxWrap.BOTH).withAnchorParagraph("owner")
        assertEquals(18f, BoxLayouter.layout(frame(18f), page, 40f, measurer).contentHeight, .001f)
        assertEquals(17.5f, BoxLayouter.layout(frame(17.5f), page, 40f, measurer).contentHeight, .001f)
        val overflow = assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(frame(16.9f), page, 40f, measurer) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, overflow.code)
    }

    @Test
    fun `fixed page band frames clip exact line ink above the text inset`() {
        val short = p("Égypt").copy(format = PdfParagraphFormat(exactLineHeight = 7.5f))
        val frame = PdfTextBox(20f, 160f, 90f, 50f, listOf(short, p("Following")),
            PdfBoxAnchor.PAGE, padding = PdfMargins(3f, 2f, 2f, 2f))
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 9f, 2f) }
        val placed = BoxLayouter.layout(frame, page, 0f, measurer, pageBand = true)
        assertEquals(3f, placed.textClipTop)
        val labels = placed.elements.filterIsInstance<PositionedText>()
        assertEquals(9f, labels.first().baseline, .001f)
        assertEquals(21.7f, labels.last().baseline, .001f)
        assertThrows(PdfRenderException::class.java) { BoxLayouter.layout(frame, page, 0f, measurer) }
    }

    @Test
    fun `unwrapped header art stays below body text without reserving extra body space`() {
        val pixel = java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB)
        pixel.setRGB(0, 0, java.awt.Color(16, 112, 176).rgb)
        val bytes = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(pixel, "png", it) }.toByteArray()
        val anchor = PdfAnchoredImage(PdfImage(bytes, 80f, 20f), 20f, 40f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
        val header = PdfPageBand(0f, 100f, listOf(p("Header").copy(anchoredImages = listOf(anchor)))).withContentReservation()
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p("MMMM")), PdfFlow(header)), FoundationLetter.fonts())).use { pdf ->
            val image = org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            val ink = (40 until 60).sumOf { y -> (20 until 80).count { x ->
                val color = java.awt.Color(image.getRGB(x, y))
                color.red < 80 && color.green < 80 && color.blue < 80
            } }
            assertTrue(ink > 20, "Body glyphs must remain visible over unwrapped page-band art")
        }
    }

    @Test
    fun `a top and bottom header picture reserves its trailing clearance and the empty anchor line`() {
        val anchor = image(42f).copy(anchor = PdfBoxAnchor.PARAGRAPH,
            distances = PdfMargins(0f, 0f, 3f, 0f))
        val baselines = listOf(PdfImageWrap.NONE, PdfImageWrap.TOP_BOTTOM).map { wrap ->
            val header = PdfPageBand(8f, 100f, listOf(p(" ").copy(anchoredImages = listOf(anchor.copy(wrap = wrap)))))
                .withContentReservation()
            val document = PdfDocument(page, listOf(p("Body")), PdfFlow(header))
            var baseline = 0f
            Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
                object : PDFTextStripper() {
                    override fun writeString(text: String, positions: List<org.apache.pdfbox.text.TextPosition>) {
                        if (text == "Body") baseline = positions.first().yDirAdj
                    }
                }.getText(pdf)
            }
            assertTrue(baseline > 0f)
            baseline
        }
        assertEquals(39f, baselines[1] - baselines[0], .001f)
    }

    @Test
    fun `a full-width fixed header frame reserves its clearance and the empty anchor line`() {
        val cases = listOf(PdfBoxWrap.NONE to null, PdfBoxWrap.BOTH to null, PdfBoxWrap.BOTH to PdfTextBoxAutoFit.HEIGHT)
        val positions = cases.map { (wrap, autoFit) ->
            val frame = PdfTextBox(20f, 18f, 200f, 20f, listOf(p("Frame")), PdfBoxAnchor.PAGE,
                padding = PdfMargins(2f, 2f, 2f, 2f), wrap = wrap)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND))
                .withAutoFit(autoFit)
                .let { if (wrap == PdfBoxWrap.NONE) it else it.withWrapPadding(PdfMargins(0f, 0f, 1f, 0f)) }
            val header = PdfPageBand(8f, 100f, listOf(frame, p(" "))).withContentReservation()
            val found = mutableMapOf<String, Float>()
            Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p("Body")), PdfFlow(header)), FoundationLetter.fonts())).use { pdf ->
                object : PDFTextStripper() {
                    override fun writeString(text: String, positions: List<org.apache.pdfbox.text.TextPosition>) {
                        if (text in setOf("Frame", "Body")) found[text] = positions.first().yDirAdj
                    }
                }.getText(pdf)
            }
            found
        }
        assertEquals(positions[0].getValue("Frame"), positions[1].getValue("Frame"), .001f)
        assertEquals(13f, positions[1].getValue("Body") - positions[0].getValue("Body"), .001f)
        assertEquals(11.001f, positions[2].getValue("Body") - positions[0].getValue("Body"), .002f)
    }

    @Test
    fun `signed paragraph relative footer offsets preserve the ordinary text baseline`() {
        val anchored = image().copy(top = -12f, anchor = PdfBoxAnchor.PARAGRAPH)
        val plain = PdfPageBand(8f, 80f, listOf(p("Footer"))).withContentReservation()
        val floating = PdfPageBand(8f, 80f, listOf(p("Footer").copy(anchoredImages = listOf(anchored)))).withContentReservation()
        val baselines = mutableListOf<Float>()
        for (footer in listOf(plain, floating)) {
            Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p("Body")), PdfFlow(footer = footer)), FoundationLetter.fonts())).use { pdf ->
                object : PDFTextStripper() {
                    override fun writeString(text: String, positions: List<org.apache.pdfbox.text.TextPosition>) {
                        if (text == "Footer") baselines += positions.first().yDirAdj
                    }
                }.getText(pdf)
            }
        }
        assertEquals(2, baselines.size)
        assertEquals(baselines[0], baselines[1], .001f)
    }

    @Test
    fun `an isolated square wrapped footer picture reserves the trailing blank paragraph below the image`() {
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        val anchor = PdfAnchoredImage(PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 200f, 12f),
            20f, 20f, PdfBoxAnchor.PARAGRAPH, PdfImageWrap.BOTH).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND))
        fun footer(picture: PdfAnchoredImage, tail: PdfParagraph = p(" ").copy(spaceAfter = 3f)): PdfPageBand =
            PdfPageBand(8f, 100f, listOf(p(" ").copy(anchoredImages = listOf(picture)), tail)).withContentReservation()

        for (offset in listOf(20f, 42f)) {
            val (elements, height) = FlowLayouter.bandContent(footer(anchor.copy(top = offset)), page, 1, 1, 1, measurer, footer = true)
            assertEquals(offset + 29f, height, .001f)
            assertEquals(183f, elements.filterIsInstance<PositionedImage>().single().top, .001f)
        }
        assertThrows(PdfRenderException::class.java) {
            FlowLayouter.bandContent(footer(anchor, p("Printed footer")), page, 1, 1, 1, measurer, footer = true)
        }
        assertThrows(PdfRenderException::class.java) {
            FlowLayouter.bandContent(footer(anchor.copy(left = 21f)), page, 1, 1, 1, measurer, footer = true)
        }
    }

}
