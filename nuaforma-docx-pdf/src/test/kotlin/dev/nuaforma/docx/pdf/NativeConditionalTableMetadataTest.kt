package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeConditionalTableMetadataTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `Word derives the painted regions from the table instead of cached condition flags`() {
        val support = NativeWordFeatureSupport(temporary)
        val original = support.bytes(source)
        val parts = PdfFixture.unzip(original)
        val document = parts.getValue(part).decodeToString()
        val record = """<w:cnfStyle w:val="000000000000" w:firstColumn="1"/>"""
        val modified = PdfFixture.zip(parts + (part to withMetadata(document, record).toByteArray()))

        fun image(bytes: ByteArray) = Loader.loadPDF(support.generate(bytes, "standard")).use {
            PDFRenderer(it).renderImageWithDPI(0, 96f)
        }

        assertImagesMatch(image(original), image(modified)) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
    }

    @Test
    fun `invalid condition flags retain a source diagnostic`() {
        NativeWordFeatureSupport(temporary).rejectChanged(source, part, "cnfStyle") {
            withMetadata(it, """<w:cnfStyle w:val="101"/>""")
        }
    }

    @Test
    fun `a single-row horizontal band has no inside rule to suppress`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source))
        val stylesPart = "word/styles.xml"
        val original = parts.getValue(stylesPart).decodeToString()
        val band = requireNotNull(Regex("""<w:tblStylePr w:type="band1Horz">.*?</w:tblStylePr>""", RegexOption.DOT_MATCHES_ALL)
            .find(original)).value
        val top = """<w:top w:val="single" w:sz="4" w:color="000000"/>"""
        val bottom = """<w:bottom w:val="single" w:sz="4" w:color="000000"/>"""
        val disabled = """<w:insideH w:val="nil"/>"""
        fun sourceWith(size: Int, inner: String): ByteArray {
            val updatedBand = band.replaceFirst("<w:tcPr>", "<w:tcPr><w:tcBorders>$top$bottom$inner</w:tcBorders>")
            assertNotEquals(band, updatedBand)
            val styles = original.replaceFirst("""<w:tblStyleRowBandSize w:val="2"/>""", """<w:tblStyleRowBandSize w:val="$size"/>""")
                .replaceFirst(band, updatedBand)
            return PdfFixture.zip(parts + (stylesPart to styles.toByteArray()))
        }
        fun image(bytes: ByteArray) = Loader.loadPDF(support.generate(bytes, "standard")).use {
            PDFRenderer(it).renderImageWithDPI(0, 96f)
        }

        assertImagesMatch(image(sourceWith(1, "")), image(sourceWith(1, disabled))) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        for (invalid in listOf(sourceWith(2, disabled), sourceWith(1, disabled.replace("nil", "double")))) {
            val failure = assertThrows(GenerationException::class.java) { support.generate(invalid, "standard") }
            assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().endsWith("/w:insideH[1]"))
        }
    }

    @Test
    fun `redundant nil interior and diagonal edges preserve a single row band`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source))
        val stylesPart = "word/styles.xml"
        val styles = parts.getValue(stylesPart).decodeToString()
            .replaceFirst("""<w:tblStyleRowBandSize w:val="2"/>""", """<w:tblStyleRowBandSize w:val="1"/>""")
        val band = requireNotNull(Regex("""<w:tblStylePr w:type="band1Horz">.*?</w:tblStylePr>""", RegexOption.DOT_MATCHES_ALL)
            .find(styles)).value
        fun nilEdges(vararg names: String) = names.joinToString("") { name -> """<w:$name w:val="nil"/>""" }
        val emptyPerimeter = nilEdges("top", "left", "bottom", "right", "insideH")
        val redundant = nilEdges("insideV", "tl2br", "tr2bl")
        fun withBorders(edges: String): ByteArray {
            val changed = band.replaceFirst("<w:tcPr>", "<w:tcPr><w:tcBorders>$edges</w:tcBorders>")
            assertNotEquals(band, changed)
            return PdfFixture.zip(parts + (stylesPart to styles.replaceFirst(band, changed).toByteArray()))
        }
        fun image(edges: String) = Loader.loadPDF(support.generate(withBorders(edges), "standard")).use {
            PDFRenderer(it).renderImageWithDPI(0, 96f)
        }

        assertImagesMatch(image(emptyPerimeter), image(emptyPerimeter + redundant)) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        val active = emptyPerimeter + """<w:tl2br w:val="single" w:sz="4" w:color="000000"/>"""
        val failure = assertThrows(GenerationException::class.java) { support.generate(withBorders(active), "standard") }
        assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().endsWith("/w:tl2br[1]"))
    }

    private fun withMetadata(xml: String, record: String): String {
        val before = xml.substringBefore("<w:tbl>")
        val after = xml.substringAfter("</w:tbl>")
        var table = xml.substringAfter("<w:tbl>").substringBefore("</w:tbl>")
        for (owner in listOf("trPr", "tcPr", "pPr")) table = table.replace("<w:$owner>", "<w:$owner>$record")
        return "$before<w:tbl>$table</w:tbl>$after"
    }

    private companion object {
        const val source = "/conditional-tables/a4/source.docx"
        const val part = "word/document.xml"
    }
}
