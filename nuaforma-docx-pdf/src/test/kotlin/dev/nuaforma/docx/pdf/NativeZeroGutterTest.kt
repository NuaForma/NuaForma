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

class NativeZeroGutterTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `zero-width gutter flags preserve ordinary and mirrored physical pages`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (layout in listOf("ordinary", "mirrored")) {
            val variants = listOf("control", "rtl-enabled", "rtl-disabled") +
                if (layout == "ordinary") listOf("top-enabled", "top-disabled") else emptyList()
            for (kind in variants) {
                val profiles = if (kind == "rtl-enabled" && paper == "a4")
                    listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
                val golden = if (layout == "ordinary") "/preferred-table-widths/$paper/" else "/mirror-indents/$paper-flip/"
                support.verify("/zero-gutter/$layout/$kind/$paper/", profiles, Regex("(?!)"), 0,
                    pageCount = if (layout == "ordinary") 1 else 4, goldenDirectory = golden)
            }
        }
    }

    @Test
    fun `cleanup retains positional preferences and complete source bytes`() {
        val support = NativeWordFeatureSupport(temporary)
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        for (path in listOf("ordinary/rtl-enabled", "ordinary/top-enabled", "mirrored/rtl-enabled")) {
            val source = support.bytes("/zero-gutter/$path/a4/source.docx")
            val output = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(source.inputStream(), output, context).changes.isEmpty())
            assertArrayEquals(source, output.toByteArray())
            val second = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(output.toByteArray().inputStream(), second, context).changes.isEmpty())
            assertArrayEquals(output.toByteArray(), second.toByteArray())
        }
    }

    @Test
    fun `malformed position flags cannot disappear during binding`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((kind, part, element) in listOf(Triple("rtl", "word/document.xml", "rtlGutter"),
            Triple("top", "word/settings.xml", "gutterAtTop"))) {
            val source = "/zero-gutter/ordinary/$kind-enabled/a4/source.docx"
            val node = "<w:$element w:val=\"1\"/>"
            for (replacement in listOf("<w:$element w:val=\"maybe\"/>", "$node$node",
                "<w:$element w:val=\"1\" unexpected=\"1\"/>",
                "<w:$element><w:t>{hidden</w:t></w:$element>",
                "<f:$element xmlns:f=\"urn:foreign\" w:val=\"1\"/>")) {
                support.rejectChanged(source, part, element) { it.replace(node, replacement) }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `ordinary positive gutters paint like the equivalent physical margins`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val paragraph = """<w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:rPr>
            <w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/>
            </w:rPr><w:t>Body anchored at the right margin</w:t></w:r></w:p>"""
        val variants = listOf("left" to "control", "right" to "rtl-enabled", "top" to "top-enabled")
        fun render(kind: String, edge: String? = null): java.awt.image.BufferedImage {
            val parts = PdfFixture.unzip(support.bytes("/zero-gutter/ordinary/$kind/$paper/source.docx")).toMutableMap()
            val name = "word/document.xml"
            val original = parts.getValue(name).decodeToString()
            val section = "<w:sectPr" + original.substringAfterLast("<w:sectPr")
            val margins = Regex("<w:pgMar\\b[^>]*/>").find(section)!!.value
            val newMargins = if (edge == null) {
                margins.dropLast(2) + " w:gutter=\"284\"/>"
            } else {
                Regex("w:$edge=\"([0-9]+)\"").replace(margins) { value ->
                    "w:$edge=\"${value.groupValues[1].toInt() + 284}\""
                }
            }
            assertNotEquals(margins, newMargins)
            parts[name] = (original.substringBefore("<w:body>") + "<w:body>" + paragraph + paragraph.replace("right", "left") +
                section.replace(margins, newMargins)).toByteArray()
            return Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                PDFRenderer(pdf).renderImageWithDPI(0, 96f)
            }
        }
        for ((edge, kind) in variants) {
            assertImagesMatch(render("control", edge), render(kind)) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
    }

    @Test
    fun `malformed widths and a positive top gutter with a fixed top margin reject at the margins`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = "/zero-gutter/ordinary/top-enabled/a4/source.docx"
        for (replacement in listOf("-120", "bad", "999999999")) {
            support.rejectChanged(source, "word/document.xml", "pgMar") { it.replaceFirst("<w:pgMar", "<w:pgMar w:gutter=\"$replacement\"") }
        }
        support.rejectChanged(source, "word/document.xml", "pgMar") {
            it.replaceFirst("<w:pgMar", "<w:pgMar w:gutter=\"120\"").replaceFirst(Regex("w:top=\"[0-9]+\""), "w:top=\"-1440\"")
        }
    }
}
