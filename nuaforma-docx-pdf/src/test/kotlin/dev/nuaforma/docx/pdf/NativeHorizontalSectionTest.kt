package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeHorizontalSectionTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `explicit default horizontal section flow retains existing actual Word and native references`(paper: String) {
        NativeWordFeatureSupport(temporary).verify("/horizontal-section-flow/$paper/", if (paper == "a4")
            listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard"),
            Regex("(?!)"), 0, golden = "/preferred-table-widths/$paper/page-1.png")
    }

    @Test
    fun `vertical rotated unknown duplicate and malformed section directions retain original diagnostics`() {
        val support = NativeWordFeatureSupport(temporary)
        for (replacement in listOf("<w:textDirection w:val=\"tbRl\"/>", "<w:textDirection w:val=\"lrTbV\"/>",
            "<w:textDirection w:val=\"unknown\"/>", "<w:textDirection/>", "<w:textDirection val=\"lrTb\"/>",
            "<w:textDirection w:val=\"lrTb\"><w:extra/></w:textDirection>",
            "<w:textDirection w:val=\"lrTb\"/><w:textDirection w:val=\"lrTb\"/>")) {
            support.rejectChanged("/horizontal-section-flow/a4/source.docx", "word/document.xml", "textDirection") {
                it.replace("<w:textDirection w:val=\"lrTb\"/>", replacement)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `one physical column retains layout with or without a section bidi flag`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes("/horizontal-section-flow/$paper/source.docx")
        val part = "word/document.xml"
        Loader.loadPDF(support.generate(source, "standard")).use { before ->
            val expected = PDFRenderer(before).renderImageWithDPI(0, 96f)
            for (flag in listOf("<w:bidi/>", """<w:bidi w:val="false"/>""")) {
                val parts = PdfFixture.unzip(source).toMutableMap()
                parts[part] = parts.getValue(part).decodeToString().replace("</w:sectPr>", "$flag</w:sectPr>").toByteArray()
                Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    assertImagesMatch(expected, PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `malformed bidi and active section numbering combinations retain precise diagnostics`() {
        val support = NativeWordFeatureSupport(temporary)
        for (extra in listOf("""<w:bidi w:val="maybe"/>""", "<w:bidi/><w:bidi/>",
            """<w:pgNumType w:start="2"/><w:bidi/>""")) {
            support.rejectChanged("/horizontal-section-flow/a4/source.docx", "word/document.xml", "bidi") {
                it.replace("</w:sectPr>", "$extra</w:sectPr>")
            }
        }
    }

    @Test
    fun `cleanup and ordinary DOCX output preserve the declared default direction`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes("/horizontal-section-flow/a4/source.docx")
        val cleaned = ByteArrayOutputStream()
        assertTrue(support.provider.cleanTemplate(source.inputStream(), cleaned, GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).changes.isEmpty())
        assertArrayEquals(source, cleaned.toByteArray())
        val output = ByteArrayOutputStream()
        support.provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
            FormatRequest(DocumentFormat.DOCX))), output, GenerationContext())
        assertTrue(PdfFixture.unzip(output.toByteArray()).getValue("word/document.xml").decodeToString().contains("textDirection"))
    }

}
