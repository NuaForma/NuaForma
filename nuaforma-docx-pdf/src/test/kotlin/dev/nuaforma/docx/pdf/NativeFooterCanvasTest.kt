package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeFooterCanvasTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `inline canvas preserves footer box and page number above a fully hidden shape`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val original = PdfFixture.unzip(support.bytes("/footer-canvas/$paper/source.docx"))
        fun source(edit: (String) -> String) = PdfFixture.zip(original + (
            "word/footer1.xml" to edit(original.getValue("word/footer1.xml").decodeToString()).toByteArray()
        ))

        fun pixels(edited: ByteArray, expectText: Boolean = true) = Loader.loadPDF(support.generate(edited, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val renderer = PDFRenderer(pdf)
            (0..1).map { page ->
                val text = PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(pdf)
                if (expectText) {
                    assertTrue(text.contains("CANVAS FOOTER"))
                    assertTrue(text.contains((page + 1).toString()))
                } else {
                    assertTrue(!text.contains("CANVAS FOOTER"))
                }
                val image = renderer.renderImageWithDPI(page, 72f)
                assertEquals(0xff15eb97.toInt(), image.getRGB(78, image.height - 44))
                image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            }
        }

        val present = pixels(source { it.replaceFirst("<wps:spPr>", """<wps:spPr bwMode="auto">""") })
        val noUnderlay = pixels(source {
            it.replaceFirst(Regex("""<wps:wsp>.*?</wps:wsp>""", RegexOption.DOT_MATCHES_ALL), "")
        })
        present.zip(noUnderlay).forEach { (actual, expected) -> assertArrayEquals(expected, actual) }

        fun emptyBox(marker: String) = source {
            it.replace(Regex("""<w:txbxContent>.*?</w:txbxContent>""", RegexOption.DOT_MATCHES_ALL),
                "<w:txbxContent><w:p>$marker</w:p></w:txbxContent>")
        }
        val empty = pixels(emptyBox(""), expectText = false)
        val marked = pixels(emptyBox("""<w:pPr><w:rPr><w:rFonts w:hint="cs"/></w:rPr></w:pPr>"""), expectText = false)
        empty.zip(marked).forEach { (expected, actual) -> assertArrayEquals(expected, actual) }

        assertThrows(GenerationException::class.java) {
            support.generate(source { it.replaceFirst("<wps:spPr>", """<wps:spPr bwMode="gray">""") }, "standard")
        }
        assertThrows(GenerationException::class.java) {
            support.generate(source { it.replace("""<a:ext cx="2540000" cy="285750"/>""", """<a:ext cx="2000000" cy="285750"/>""") },
                "standard")
        }
    }
}
