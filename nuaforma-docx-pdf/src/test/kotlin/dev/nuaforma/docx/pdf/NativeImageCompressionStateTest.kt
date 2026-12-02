package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfProcessValidator
import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.*
import javax.imageio.ImageIO

class NativeImageCompressionStateTest {
    @TempDir lateinit var temporary: Path

    private fun bytes(path: String) = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }

    private fun hash(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun text(document: PDDocument) = PDFTextStripper().getText(document).replace(Regex("\\s+"), " ").trim()

    private fun configured(): DocxPdfProvider {
        val fonts = listOf("Regular" to "regular", "Bold" to "bold", "Italic" to "italic", "BoldItalic" to "boldItalic").map { (file, face) ->
            NativePdfFont("Liberation Sans", face, bytes("/own-engine-fonts/LiberationSans-$file.ttf"))
        }
        val directory = Path.of(System.getProperty("nuaforma.pdf.validation"))
        val classpath = Files.list(directory).use { paths -> paths.filter { it.toString().endsWith(".jar") }.sorted().toList() }
        val validator = PdfProcessValidator(Path.of(System.getProperty("nuaforma.pdf.validation.java")), classpath, temporary)
        return DocxPdfProvider(NativePdfConfiguration(fonts, validator))
    }

    private fun generate(provider: DocxPdfProvider, source: ByteArray, profile: String, output: ByteArrayOutputStream = ByteArrayOutputStream()): ByteArray {
        provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
            FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output,
            GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        return output.toByteArray()
    }

    private class Images(page: PDPage) : PDFGraphicsStreamEngine(page) {
        val placements = mutableListOf<Rectangle2D>()

        override fun drawImage(image: PDImage) {
            placements += graphicsState.currentTransformationMatrix.createAffineTransform()
                .createTransformedShape(Rectangle2D.Float(0f, 0f, 1f, 1f)).bounds2D
        }

        override fun appendRectangle(a: Point2D, b: Point2D, c: Point2D, d: Point2D) {}

        override fun clip(rule: Int) {}

        override fun moveTo(x: Float, y: Float) {}

        override fun lineTo(x: Float, y: Float) {}

        override fun curveTo(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) {}

        override fun getCurrentPoint(): Point2D = Point2D.Float()

        override fun closePath() {}

        override fun endPath() {}

        override fun strokePath() {}

        override fun fillPath(rule: Int) {}

        override fun fillAndStrokePath(rule: Int) {}

        override fun shadingFill(name: COSName) {}

    }

    private fun placements(page: PDPage): List<Rectangle2D> = Images(page).also { it.processPage(page) }.placements
        .sortedWith(compareByDescending<Rectangle2D> { it.y }.thenBy { it.x })

    @Test
    fun `two right aligned footer pictures share one line without counting its trailing space`() {
        val source = PdfFixture.unzip(bytes("/passive-print-metadata/image-save-dpi/control/a4/source.docx"))
        val part = "word/footer1.xml"
        val original = source.getValue(part).decodeToString()
        val opening = requireNotNull(Regex(".*?<w:ftr\\b[^>]*>", RegexOption.DOT_MATCHES_ALL).find(original)).value
        val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(original)).value
        val secondDrawing = drawing.replace(Regex("(:docPr id=\")([0-9]+)")) { it.groupValues[1] + "80" }
        assertNotEquals(drawing, secondDrawing)

        fun fixture(tail: String): ByteArray {
            val xml = opening + """<w:tbl><w:tblPr><w:tblW w:w="4500" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4500"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="4500" w:type="dxa"/></w:tcPr>
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/><w:jc w:val="right"/>
                <w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="18"/></w:rPr></w:pPr>
                <w:r>$drawing</w:r><w:r>$secondDrawing</w:r>$tail</w:p></w:tc></w:tr></w:tbl></w:ftr>"""
            return PdfFixture.zip(source + (part to xml.toByteArray()))
        }

        val provider = configured()
        val space = """<w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="18"/>
            </w:rPr><w:t xml:space="preserve"> </w:t></w:r>"""
        fun pdf(tail: String) = Loader.loadPDF(generate(provider, fixture(tail), "standard"))
        pdf("").use { plain ->
            pdf(space).use { spaced ->
                val rectangles = placements(plain.getPage(0)).filter { it.y < 100 }.sortedBy { it.x }
                assertEquals(2, rectangles.size)
                assertEquals(rectangles[0].maxX, rectangles[1].minX, .01)
                assertEquals(rectangles[0].minY, rectangles[1].minY, .01)
                assertEquals(placements(plain.getPage(0)), placements(spaced.getPage(0)))
                assertImagesMatch(PDFRenderer(plain).renderImageWithDPI(0, 144f), PDFRenderer(spaced).renderImageWithDPI(0, 144f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        for (invalid in listOf("<w:r><w:t>VISIBLE</w:t></w:r>", space.replace("<w:sz", "<w:i/><w:sz"))) {
            val output = ByteArrayOutputStream()
            assertThrows(GenerationException::class.java) { generate(provider, fixture(invalid), "standard", output) }
            assertEquals(0, output.size())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `compression hints preserve all body header and footer images across validated PDF profiles`(paper: String) {
        val folder = "/image-compression-states/$paper/"
        val source = bytes(folder + "source.docx")
        val control = bytes(folder + "control-source.docx")
        val reference = bytes(folder + "word-reference.pdf")
        val controlReference = bytes(folder + "control-word-reference.pdf")
        val golden = bytes(folder + "page-1.png")
        val proof = bytes(folder + "golden-provenance.json").decodeToString()
        for (value in listOf(source, control, reference, controlReference, golden)) assertTrue(proof.contains(hash(value)))
        assertTrue(bytes(folder + "word-reference.pdf.provenance.json").decodeToString().contains(hash(source)))
        assertTrue(bytes(folder + "control-word-reference.pdf.provenance.json").decodeToString().contains(hash(control)))
        val provider = configured()
        val clean = ByteArrayOutputStream()
        assertTrue(provider.cleanTemplate(source.inputStream(), clean, GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).changes.isEmpty())
        assertArrayEquals(source, clean.toByteArray())
        val output = Files.createDirectories(Path.of("build/262-image-compression-states"))
        Loader.loadPDF(reference).use { word ->
            Loader.loadPDF(controlReference).use { plainWord ->
                assertEquals(1, word.numberOfPages)
                assertImagesMatch(PDFRenderer(plainWord).renderImageWithDPI(0, 96f), PDFRenderer(word).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
            val expected = placements(word.getPage(0))
            assertEquals(7, expected.size)
            for (profile in listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b")) {
                val rendered = generate(provider, source, profile)
                Files.write(output.resolve("$paper-$profile.pdf"), rendered)
                Loader.loadPDF(rendered).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    assertEquals(text(word), text(actual))
                    assertEquals(word.getPage(0).mediaBox.width, actual.getPage(0).mediaBox.width, .1f)
                    assertEquals(word.getPage(0).mediaBox.height, actual.getPage(0).mediaBox.height, .1f)
                    val found = placements(actual.getPage(0))
                    assertEquals(7, found.size)
                    for ((before, after) in expected.zip(found)) {
                        assertEquals(before.x, after.x, .03)
                        assertEquals(before.y, after.y, .03)
                        assertEquals(before.width, after.width, .03)
                        assertEquals(before.height, after.height, .03)
                    }
                    assertTrue(actual.getPage(0).resources.fontNames.all { actual.getPage(0).resources.getFont(it).isEmbedded })
                    assertImagesMatch(ImageIO.read(golden.inputStream()), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
        }
    }

    private fun changed(source: ByteArray, part: String, replacement: String): ByteArray = ByteArrayOutputStream().also { result ->
        ZipOutputStream(result).use { output -> ZipInputStream(source.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                val original = input.readBytes()
                val changed = if (entry.name == part) {
                    val before = original.decodeToString()
                    val after = Regex("cstate=\"[^\"]*\"").replaceFirst(before, replacement)
                    assertNotEquals(before, after)
                    after.toByteArray()
                } else original
                output.putNextEntry(ZipEntry(entry.name)); output.write(changed); output.closeEntry()
            }
        } }
    }.toByteArray()

    @Test
    fun `invalid original image attributes fail atomically with their exact story and source path`() {
        val provider = configured()
        val source = bytes("/image-compression-states/a4/source.docx")
        for (part in listOf("word/document.xml", "word/header1.xml", "word/footer1.xml")) {
            for (replacement in listOf("cstate=\"unknown\"", "cstate=\"Print\"", "cstate=\"\"", "a:cstate=\"print\"",
                "cstate=\"print\" extra=\"1\"", "cstate=\"print\" r:link=\"external\"")) {
                val output = ByteArrayOutputStream()
                val failure = assertThrows(GenerationException::class.java) { generate(provider, changed(source, part, replacement), "standard", output) }
                assertEquals(0, output.size())
                val diagnostic = failure.diagnostics.single()
                assertEquals(part, diagnostic.part)
                assertTrue(diagnostic.sourceContext?.path.orEmpty().endsWith("blip[1]"))
                assertEquals("Unsupported original embedded image attribute or compression state", diagnostic.sourceContext?.explanation)
            }
        }
    }

}
