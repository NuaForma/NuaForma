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
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeHeaderParagraphFrameTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `the first header frame uses the header origin before paragraph spacing`() {
        val support = NativeWordFeatureSupport(temporary)
        val relative = support.bytes(fixture)
        val absolute = rewrite(relative) { header ->
            header.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
        }
        assertSamePage(support, relative, absolute)
    }

    @Test
    fun `a later fixed header frame uses its unprinted paragraph origin`() {
        val support = NativeWordFeatureSupport(temporary)
        val prefix = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr></w:p>"""
        val later = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "").replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val absolute = rewrite(later) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>482600""")
        }
        assertSamePage(support, later, absolute)

        val withVisibleHost = rewrite(support.bytes(fixture)) {
            it.replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(withVisibleHost, "standard", output)
        }
        assertEquals(0, output.size())
        val diagnostic = failure.diagnostics.single()
        assertEquals(part, diagnostic.part)
        assertTrue(diagnostic.sourceContext?.path.orEmpty().contains("positionV"))
    }

    @Test
    fun `an isolated fixed page frame can carry the saved no-overlap flag`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
        }
        val noOverlap = rewrite(absolute) { it.replace("""allowOverlap="1"""", """allowOverlap="0"""") }
        assertSamePage(support, noOverlap, absolute)
        val nonIsolated = rewrite(noOverlap) { it.replaceFirst("<w:p>", "<w:p/><w:p>") }
        assertThrows(GenerationException::class.java) { support.generate(nonIsolated, "standard") }
    }

    @Test
    fun `an isolated header frame resolves its margin width and page height percentages`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
                .replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                    """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<wp:posOffset>3175000", "<wp:posOffset>720090")
                .replace("""cx="2286000" cy="508000"""", """cx="6120130" cy="320764"""")
        }
        val relative = rewrite(absolute) {
            val sizing = """<wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>100000</wp14:pctWidth></wp14:sizeRelH>
                <wp14:sizeRelV relativeFrom="page"><wp14:pctHeight>3000</wp14:pctHeight></wp14:sizeRelV>"""
            it.replace("""<wp:positionH relativeFrom="page"><wp:posOffset>720090</wp:posOffset>""",
                """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align>""")
                .replace("</wp:anchor>", "$sizing</wp:anchor>")
        }
        // The fixed reference rounds the percentage-derived height to a whole EMU.
        assertSamePage(support, relative, absolute, pixelDrift = .001)
    }

    private fun assertSamePage(support: NativeWordFeatureSupport, source: ByteArray, reference: ByteArray, pixelDrift: Double = 0.0) {
        Loader.loadPDF(support.generate(source, "standard")).use { actual ->
            Loader.loadPDF(support.generate(reference, "standard")).use { expected ->
                assertEquals(1, actual.numberOfPages)
                assertEquals(1, expected.numberOfPages)
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = pixelDrift
                    threshold = 1
                }
            }
        }
    }

    private fun rewrite(source: ByteArray, change: (String) -> String): ByteArray {
        val parts = PdfFixture.unzip(source).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        val changed = change(original)
        check(changed != original)
        parts[part] = changed.toByteArray()
        return PdfFixture.zip(parts)
    }

    private companion object {
        const val fixture = "/header-paragraph-frame/a4-relative.docx"
        const val part = "word/header7.xml"
    }
}
