package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.PageLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PdfImagePaddingTest {

    private fun image(): PdfImage {
        val pixels = BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB)
        for (x in 0..1) for (y in 0..1) pixels.setRGB(x, y, 0xFF0000)
        return PdfImage(ByteArrayOutputStream().also { ImageIO.write(pixels, "png", it) }.toByteArray(), 20f, 10f)
    }

    @Test
    fun `inline padding preserves immutable image identity and contributes to natural object metrics`() {
        val original = PdfImageRun(image())
        val padded = original.withPadding(PdfMargins(5f, 7f, 3f, 4f))
        assertEquals(PdfMargins(0f, 0f, 0f, 0f), original.padding)
        assertEquals(padded.padding, padded.copy().padding)
        assertEquals(padded, padded.copy())
        assertTrue(padded.withLineClipping(true).copy().clipToLine)
        assertTrue(padded.withLineClipping(true).withPadding(original.padding).clipToLine)
        assertFalse(original.clipToLine)
        assertNotEquals(original, padded)
        val p = PdfParagraph(listOf(padded), format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        assertEquals(18f to 18f, PageLayouter.automaticBox(p, TextMeasurer { _, _ -> TextMetrics(0f, 8f, 2f) }))
        assertThrows(IllegalArgumentException::class.java) { original.withPadding(PdfMargins(14_400f, 0f, 0f, 0f)) }
    }

    @Test
    fun `a standalone inline image is centered in its full vertical grid slot`() {
        val picture = PdfImageRun(image()).withLineClipping(true)
        val paragraph = PdfParagraph(listOf(picture), format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        val measure = TextMeasurer { _, _ -> TextMetrics(0f, 8f, 2f) }
        val onGrid = paragraph.withLineGridPitch(18f)
        assertEquals(10f to 10f, PageLayouter.automaticBox(paragraph, measure))
        assertEquals(18f to 14f, PageLayouter.automaticBox(onGrid, measure))
        assertEquals(listOf(picture), onGrid.runs)
        assertEquals(10f to 10f, PageLayouter.automaticBox(paragraph.withLineGridPitch(10f), measure))
        val mixed = paragraph.copy(runs = listOf(picture, PdfTextRun("Caption", PdfTextStyle("regular", 10f))))
        assertThrows(IllegalArgumentException::class.java) { mixed.withLineGridPitch(18f) }
    }

    @Test
    fun `padding moves pixels and following text without resizing the image`() {
        val run = PdfImageRun(image()).withPadding(PdfMargins(5f, 7f, 3f, 4f))
        val p = PdfParagraph(listOf(run, PdfTextRun("X", PdfTextStyle("regular", 12f))), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 40f))
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        for (flow in listOf(null, PdfFlow())) for (paragraph in listOf(p, p.copy(semantics = PdfBlockSemantics("padded-image", PdfSemanticRole.PARAGRAPH))))
            Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph), flow), FoundationLetter.fonts())).use { pdf ->
            val raster = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertEquals(0xFF0000, raster.getRGB(25, 40) and 0xFFFFFF)
            assertEquals(0xFFFFFF, raster.getRGB(21, 40) and 0xFFFFFF)
            val positions = mutableListOf<TextPosition>()
            object : PDFTextStripper() {

                override fun processTextPosition(text: TextPosition) {
                    positions += text
                    super.processTextPosition(text)
                }

            }.getText(pdf)
            assertEquals(51f, positions.single { it.unicode == "X" }.xDirAdj, .01f)
        }
    }

    @Test
    fun `exact leading may overlap virtual space but actual image pixels cannot leave the page`() {
        val run = PdfImageRun(image()).withPadding(PdfMargins(0f, 0f, 100f, 0f))
        val p = PdfParagraph(listOf(run), 0f, 0f, PdfParagraphFormat(exactLineHeight = 40f))
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, listOf(p), PdfFlow()), FoundationLetter.fonts()) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        assertEquals("Inline image exceeds physical top boundary; required=58.0 pt; available=0.0 pt", error.message)
    }

    @Test
    fun `explicit line clipping removes only protruding image pixels and follows physical translations`() {
        val run = PdfImageRun(image()).withPadding(PdfMargins(0f, 0f, 10f, 0f)).withLineClipping(true)
        val p = PdfParagraph(listOf(run), 0f, 0f, PdfParagraphFormat(exactLineHeight = 20f),
            semantics = PdfBlockSemantics("clipped-image", PdfSemanticRole.PARAGRAPH))
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            val raster = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertEquals(0xFFFFFF, raster.getRGB(25, 18) and 0xFFFFFF)
            assertEquals(0xFF0000, raster.getRGB(25, 22) and 0xFFFFFF)
            assertEquals(0xFFFFFF, raster.getRGB(25, 28) and 0xFFFFFF)
        }
        val clipped = run.withPadding(PdfMargins(0f, 0f, 100f, 0f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p.copy(runs = listOf(clipped))), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals(0xFFFFFF, PDFRenderer(pdf).renderImageWithDPI(0, 72f).getRGB(25, 22) and 0xFFFFFF)
        }
        val invalid = clipped.copy(image = PdfImage(ByteArray(24), 20f, 10f))
        val error = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, listOf(p.copy(runs = listOf(invalid))), PdfFlow()), FoundationLetter.fonts())
        }
        assertEquals(PdfFailureCode.INVALID_RESOURCE, error.code)
    }

    @Test
    fun `signed inline image shifts preserve the text baseline and clip to exact line spacing`() {
        val run = PdfImageRun(image()).withLineClipping(true)
        val text = PdfTextRun("X", PdfTextStyle("regular", 12f))
        val format = PdfParagraphFormat(exactLineHeight = 24f)
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))

        fun render(shift: Float, following: PdfTextRun = text): Pair<List<Int>, Pair<Float, Float>> {
            val shifted = run.withBaselineShift(shift)
            assertEquals(shift, shifted.copy().baselineShift)
            assertEquals(shift, shifted.withPadding(PdfMargins(1f, 2f, 3f, 4f)).baselineShift)
            assertEquals(shift, shifted.withLineClipping(false).baselineShift)
            val paragraph = PdfParagraph(listOf(shifted, following), 0f, 0f, format)
            return Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
                val raster = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
                val redRows = (0 until raster.height).filter { raster.getRGB(25, it) and 0xFFFFFF == 0xFF0000 }
                val stripper = object : PDFTextStripper() {
                    lateinit var position: TextPosition

                    override fun processTextPosition(text: TextPosition) {
                        position = text
                        super.processTextPosition(text)
                    }
                }
                stripper.getText(pdf)
                redRows to (stripper.position.xDirAdj to stripper.position.yDirAdj)
            }
        }

        val (unshifted, baseline) = render(0f)
        val (raised, raisedBaseline) = render(8f)
        val (lowered, loweredBaseline) = render(-8f)
        assertTrue(unshifted.isNotEmpty())
        assertEquals(unshifted.map { it - 8 }.filter { it >= 20 }, raised)
        assertEquals(unshifted.map { it + 8 }.filter { it < 44 }, lowered)
        assertEquals(baseline, raisedBaseline)
        assertEquals(baseline, loweredBaseline)
        val wrappedText = text.copy(text = "X wraps across several words in this exact-height paragraph.")
        val (wrapped, _) = render(-8f, wrappedText)
        assertEquals(unshifted.map { it + 8 }, wrapped)
        val natural = PdfParagraph(listOf(run.withBaselineShift(8f), text))
        val error = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, listOf(natural), PdfFlow()), FoundationLetter.fonts())
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
    }

    @Test
    fun `a clipped picture and its text stay inside the owning unequal column`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val text = PdfTextRun("X", PdfTextStyle("regular", 10f))
        val regular = PdfParagraph(listOf(text), format = PdfParagraphFormat(exactLineHeight = 16f))
        val columnBreak = PdfPageBreak(text.style).withColumnAdvance()
        val right = regular.copy(runs = listOf(columnBreak) + regular.runs)
        val run = PdfImageRun(image()).withLineClipping(true).withBaselineShift(-6f)
        val columns = PdfBodyColumns(2, 20f, firstWidth = 65f)

        fun render(image: PdfImageRun, format: PdfParagraphFormat): ByteArray {
            val owner = PdfParagraph(listOf(image, text), format = format)
            val sequence = PdfPageSequence(page, listOf(regular, right, owner), PdfFlow()).withBodyColumns(columns)
            return PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())
        }

        val formats = listOf(PdfParagraphFormat(exactLineHeight = 20f),
            PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(.9f)))
        for (format in formats) {
            Loader.loadPDF(render(run, format)).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val raster = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
                val painted = (0 until raster.height).filter { raster.getRGB(110, it) and 0xFFFFFF == 0xFF0000 }
                assertTrue(painted.isNotEmpty())
                assertTrue(painted.all { raster.getRGB(30, it) and 0xFFFFFF != 0xFF0000 })
            }
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            render(run.withLineClipping(false), formats.first())
        }.code)
    }

    @Test
    fun `automatic spacing keeps shifted image size and measures text leading around it`() {
        val run = PdfImageRun(image()).withLineClipping(true)
        val text = PdfTextRun("X", PdfTextStyle("regular", 10f))
        val format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(.9f))
        val measure = TextMeasurer { _, _ -> TextMetrics(1f, 8f, 2f) }

        fun line(shift: Float, image: PdfImageRun = run): Pair<Float, Float> =
            requireNotNull(PageLayouter.automaticBox(PdfParagraph(listOf(image.withBaselineShift(shift), text), format = format), measure))

        val (raisedHeight, raisedBaseline) = line(4f)
        assertEquals(15f, raisedHeight, .001f)
        assertEquals(13.2f, raisedBaseline, .001f)
        val (loweredHeight, loweredBaseline) = line(-4f)
        assertEquals(11f, loweredHeight, .001f)
        assertEquals(8f, loweredBaseline, .001f)

        val tallPicture = run.withPadding(PdfMargins(5f, 5f, 5f, 5f))
        val (overlappingHeight, overlappingBaseline) = line(-4f, tallPicture)
        assertEquals(19f, overlappingHeight, .001f)
        assertEquals(15.2f, overlappingBaseline, .001f)
        val (deepHeight, deepBaseline) = line(-14f, tallPicture)
        assertEquals(21f, deepHeight, .001f)
        assertEquals(8f, deepBaseline, .001f)
    }

}
