package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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
