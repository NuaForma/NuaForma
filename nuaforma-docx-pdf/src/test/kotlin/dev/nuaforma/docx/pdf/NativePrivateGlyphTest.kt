package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfFontEmbedding
import dev.nuaforma.pdf.PdfProcessValidator
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.Arguments
import java.util.stream.Stream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import javax.imageio.ImageIO

class NativePrivateGlyphTest {
    companion object {

        @JvmStatic
        fun fixtures(): Stream<Arguments> = listOf("private-glyphs", "private-glyph-natural-lines").flatMap { fixture ->
            PdfFontEmbedding.entries.map { embedding -> Arguments.of(fixture, embedding) }
        }.stream()

    }

    @TempDir lateinit var temporary: Path
    private val equivalents = mapOf('\u2709' to '\uF003', '\u2665' to '\uF004', '\u2713' to '\uF00C', '\u00D7' to '\uF00D')

    private fun bytes(path: String) = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }

    private fun hash(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun configured(embedding: PdfFontEmbedding, symbols: Boolean = true): DocxPdfProvider {
        val fonts = listOf("Regular" to "regular", "Bold" to "bold", "Italic" to "italic", "BoldItalic" to "boldItalic").map { (file, face) ->
            NativePdfFont("Liberation Sans", face, bytes("/own-engine-fonts/LiberationSans-$file.ttf"))
        } + if (symbols) listOf(NativePdfFont("Font Awesome 6 Free Solid", "regular", bytes("/own-engine-fonts/FontAwesomeFree-Solid.ttf"), embedding)) else emptyList()
        val validation = Path.of(System.getProperty("nuaforma.pdf.validation"))
        val classpath = Files.list(validation).use { paths -> paths.filter { it.toString().endsWith(".jar") }.sorted().toList() }
        return DocxPdfProvider(NativePdfConfiguration(fonts, PdfProcessValidator(Path.of(System.getProperty("nuaforma.pdf.validation.java")), classpath, temporary)))
    }

    private fun generate(provider: DocxPdfProvider, source: ByteArray, profile: String): ByteArray {
        val output = ByteArrayOutputStream()
        provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
            FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output, GenerationContext())
        return output.toByteArray()
    }

    private fun glyphs(document: PDDocument): List<TextPosition> {
        val result = mutableListOf<TextPosition>()
        val reader = object : PDFTextStripper() {

            override fun processTextPosition(text: TextPosition) {
                if (text.font.name.contains("FontAwesome")) result += text
                super.processTextPosition(text)
            }

        }
        reader.getText(document)
        return result
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    fun `private glyphs retain exact alias-control pixels and original characters in independently validated PDF profiles`(fixture: String, embedding: PdfFontEmbedding) {
        val provider = configured(embedding)
        val output = Files.createDirectories(Path.of("build/private-glyph-fixtures/$fixture/${embedding.name.lowercase()}"))
        for (paper in listOf("a4", "letter")) {
            val folder = "/$fixture/$paper/"
            val source = bytes(folder + "source.docx")
            val original = source.copyOf()
            val control = bytes(folder + "control-source.docx")
            val reference = bytes(folder + "control-word-reference.pdf")
            val wordProof = bytes(folder + "control-word-reference.pdf.provenance.json").decodeToString()
            val proof = bytes(folder + "golden-provenance.json").decodeToString()
            val golden = bytes(folder + "page-1.png")
            assertTrue(wordProof.contains(hash(control)) && wordProof.contains(hash(reference)))
            for (value in listOf(source, control, reference, golden)) assertTrue(proof.contains(hash(value)))
            val clean = ByteArrayOutputStream()
            assertTrue(provider.cleanTemplate(source.inputStream(), clean, GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).changes.isEmpty())
            assertArrayEquals(source, clean.toByteArray())
            Loader.loadPDF(reference).use { word ->
                val expected = PDFTextStripper().getText(word).map { equivalents[it] ?: it }.joinToString("").replace(Regex("\\s+"), " ").trim()
                val expectedGlyphs = glyphs(word)
                assertEquals(4, expectedGlyphs.size)
                for (profile in listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b")) {
                    val rendered = generate(provider, source, profile)
                    Files.write(output.resolve("$paper-$profile.pdf"), rendered)
                    Loader.loadPDF(rendered).use { actual ->
                        assertEquals(1, actual.numberOfPages)
                        assertEquals(expected, PDFTextStripper().getText(actual).replace(Regex("\\s+"), " ").trim())
                        val actualGlyphs = glyphs(actual)
                        assertEquals(4, actualGlyphs.size)
                        for ((before, after) in expectedGlyphs.zip(actualGlyphs)) {
                            assertEquals(equivalents.getValue(before.unicode.single()).toString(), after.unicode)
                            assertEquals(before.xDirAdj, after.xDirAdj, .2f)
                            assertEquals(before.yDirAdj, after.yDirAdj, .1f)
                            assertEquals(before.widthDirAdj, after.widthDirAdj, .05f)
                        }
                        val page = actual.getPage(0)
                        val embedded = page.resources.fontNames.map { page.resources.getFont(it) }
                        assertTrue(embedded.all { it.isEmbedded })
                        assertEquals(embedding == PdfFontEmbedding.SUBSET, embedded.single { it.name.contains("FontAwesome") }.name.contains('+'))
                        assertImagesMatch(ImageIO.read(golden.inputStream()), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                            pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                        }
                    }
                }
            }
            assertArrayEquals(original, source)
        }
    }

    @Test
    fun `explicit Word symbol keeps its named face glyph and text color`() {
        val provider = configured(PdfFontEmbedding.SUBSET)
        val part = "word/document.xml"
        val parts = PdfFixture.parts()
        val source = parts.getValue(part).decodeToString().replace("<w:b/>", """<w:color w:val="336699"/>""")
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        val authored = """<w:sym w:font="Font Awesome 6 Free Solid" w:char="F0A1"/>"""
        val literal = """<w:rFonts w:ascii="Font Awesome 6 Free Solid" w:hAnsi="Font Awesome 6 Free Solid"/>"""

        fun observed(mark: String, properties: String = ""): ByteArray {
            val xml = source.replace("<w:t>Hello {name}</w:t>", mark)
                .replace("<w:rPr>", "<w:rPr>$properties")
            return PdfFixture.zip(parts + (part to xml.toByteArray()))
        }

        val expected = generate(provider, observed("<w:t>&#xF0A1;</w:t>", literal), "standard")
        val actual = generate(provider, observed(authored), "standard")
        Loader.loadPDF(expected).use { pua ->
            Loader.loadPDF(actual).use { wordSymbol ->
                assertEquals("\uF0A1", glyphs(wordSymbol).single().unicode)
                assertImagesMatch(PDFRenderer(pua).renderImageWithDPI(0, 96f),
                    PDFRenderer(wordSymbol).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        }
        for (invalid in listOf(authored.replace("F0A1", "D052"), authored.replace("F0A1", "oops"),
            authored + "<w:t>Unexpected mixed run</w:t>")) {
            val problem = assertThrows(GenerationException::class.java) {
                generate(provider, observed(invalid), "standard")
            }
            assertEquals(DiagnosticCodes.UNSUPPORTED_INPUT, problem.diagnostics.single().code)
        }
    }

    @Test
    fun `page-band table symbols keep their explicit named glyph`() {
        val provider = configured(PdfFontEmbedding.SUBSET)
        val effects = """<w:color w:val="336699"/>"""
        val symbol = """<w:r><w:rPr>$effects</w:rPr><w:sym w:font="Font Awesome 6 Free Solid" w:char="F0A1"/></w:r>"""
        val literal = """<w:r><w:rPr><w:rFonts w:ascii="Font Awesome 6 Free Solid" w:hAnsi="Font Awesome 6 Free Solid"/>
            $effects</w:rPr><w:t>&#xF0A1;</w:t></w:r>"""
        for (band in listOf("header", "footer")) {
            val expected = generate(provider, pageBandSymbolFixture(band, literal), "standard")
            val actual = generate(provider, pageBandSymbolFixture(band, symbol), "standard")
            Loader.loadPDF(expected).use { pua ->
                Loader.loadPDF(actual).use { wordSymbol ->
                    assertEquals(1, glyphs(wordSymbol).count { it.unicode == "\uF0A1" })
                    assertImagesMatch(PDFRenderer(pua).renderImageWithDPI(0, 96f),
                        PDFRenderer(wordSymbol).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    private fun pageBandSymbolFixture(band: String, run: String): ByteArray {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        val doc = "word/document.xml"
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val reference = """<w:${band}Reference xmlns:r="$rel" w:type="default" r:id="rIdSymbolBand"/>"""
        parts[doc] = parts.getValue(doc).decodeToString()
            .replace("<w:t>Hello {name}</w:t>", "<w:t>Body text</w:t>")
            .replace("<w:sectPr>", "<w:sectPr>$reference")
            .replace("<w:pgMar ", """<w:pgMar w:header="720" w:footer="720" """).toByteArray()
        val root = if (band == "header") "hdr" else "ftr"
        val name = "${band}1.xml"
        parts["word/$name"] = """
            <w:$root xmlns:w="${PdfFixture.W}"><w:tbl><w:tblPr><w:tblW w:w="3200" w:type="dxa"/>
            <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
            </w:tblPr><w:tblGrid><w:gridCol w:w="3200"/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:tcW w:w="3200" w:type="dxa"/></w:tcPr><w:p>$run</w:p></w:tc></w:tr>
            </w:tbl></w:$root>
        """.trimIndent().toByteArray()
        val types = "[Content_Types].xml"
        val override = """<Override PartName="/word/$name" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.$band+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$override</Types>").toByteArray()
        val relationships = "word/_rels/document.xml.rels"
        val target = """<Relationship Id="rIdSymbolBand" Type="$rel/$band" Target="$name"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$target</Relationships>").toByteArray()
        return PdfFixture.zip(parts)
    }
    @Test
    fun `a missing symbol family fails without publishing bytes instead of selecting another font`() {
        val output = ByteArrayOutputStream()
        val source = bytes("/private-glyphs/a4/source.docx")
        val provider = configured(PdfFontEmbedding.SUBSET, symbols = false)
        assertThrows(GenerationException::class.java) {
            provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, GenerationContext())
        }
        assertEquals(0, output.size())
    }

}
