package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeListPageBreakTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `explicit page breaks retain list numbering and continuation geometry from Word`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (variant in listOf("middle", "leading", "trailing", "consecutive", "empty-first", "empty-last")) {
            val resource = "/list-page-breaks/$variant/$paper/"
            val profiles = if (paper == "a4" && !variant.startsWith("empty-"))
                listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            val pages = when (variant) { "consecutive" -> 5; "trailing", "empty-first", "empty-last" -> 2; else -> 3 }
            support.verify(resource, profiles, Regex("L[01][01]_(?:START|TAIL)|END_LIST_PAGE_BREAK|[12][.]"),
                if (variant.startsWith("empty-")) 4 else 6, pageCount = pages)
        }
    }

    @Test
    fun `a page break in a line grid starts the following page on the same baseline`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(support.bytes("/list-page-breaks/leading/a4/source.docx"))
        val source = entries.getValue(part).decodeToString()
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val markers = Regex("BEFORE_GRID_BREAK|AFTER_GRID_BREAK|NEXT_GRID_LINE")
        fun paragraph(text: String) = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/></w:pPr><w:r>$text</w:r></w:p>"""
        val before = paragraph("<w:t>BEFORE_GRID_BREAK</w:t>")
        val gap = paragraph("""<w:br w:type="page"/>""")
        val after = paragraph("<w:t>AFTER_GRID_BREAK</w:t>")
        val next = paragraph("<w:t>NEXT_GRID_LINE</w:t>")
        val grid = section.replace(Regex("""<w:docGrid\b[^>]*/>"""), "")
            .replace("</w:sectPr>", """<w:docGrid w:type="lines" w:linePitch="360"/></w:sectPr>""")
        val body = source.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL),
            "<w:body>$before$gap$after$next$grid</w:body>")
        val generated = support.generate(PdfFixture.zip(entries + (part to body.toByteArray())), "standard")
        Loader.loadPDF(generated).use { output ->
            assertEquals(2, output.numberOfPages)
            val found = support.positions(output, markers)
            assertEquals(1, found.getValue("1:BEFORE_GRID_BREAK").page)
            assertEquals(2, found.getValue("2:AFTER_GRID_BREAK").page)
            assertEquals(2, found.getValue("2:NEXT_GRID_LINE").page)
            assertEquals(found.getValue("1:BEFORE_GRID_BREAK").y, found.getValue("2:AFTER_GRID_BREAK").y, .01f)
            assertEquals(18f, found.getValue("2:NEXT_GRID_LINE").y - found.getValue("2:AFTER_GRID_BREAK").y, .05f)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `a leading hard break moves a kept numbered heading and retains its number`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        fun source(variant: String, keep: Boolean): ByteArray {
            val bytes = support.bytes("/list-page-breaks/$variant/$paper/source.docx")
            if (!keep) return bytes
            val part = "word/document.xml"
            val xml = PdfFixture.unzip(bytes)
            val document = xml.getValue(part).decodeToString()
            check(document.contains("<w:pPr>"))
            return PdfFixture.zip(xml + (part to document.replace("<w:pPr>", "<w:pPr><w:keepNext/>").toByteArray()))
        }
        Loader.loadPDF(support.generate(source("leading", false), "standard")).use { existing ->
            Loader.loadPDF(support.generate(source("leading", true), "standard")).use { kept ->
                assertEquals(3, kept.numberOfPages)
                assertEquals(existing.numberOfPages, kept.numberOfPages)
                for (page in 0 until kept.numberOfPages) {
                    assertImagesMatch(PDFRenderer(existing).renderImageWithDPI(page, 96f),
                        PDFRenderer(kept).renderImageWithDPI(page, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(source("middle", true), "standard")
        }
        assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty().contains("paragraph keep rules"))
    }

}
