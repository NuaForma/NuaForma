package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeRunRevisionsTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `tracked plain text renders like the accepted changes in Word`() {
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(fixture(tracked = false), "standard")).use { accepted ->
            Loader.loadPDF(support.generate(fixture(tracked = true, utc = "2026-12-11T12:00:00Z"), "standard")).use { tracked ->
                val printed = PDFTextStripper().getText(tracked).trim()
                assertEquals("Before inserted text after", printed)
                assertEquals(PDFTextStripper().getText(accepted).trim(), printed)
                assertImagesMatch(PDFRenderer(accepted).renderImageWithDPI(0, 96f), PDFRenderer(tracked).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    @Test
    fun `a complete inserted reference stays live after Word revision markup is omitted`() {
        val support = NativeWordFeatureSupport(temporary)
        val bookmark = """<w:bookmarkStart w:id="7" w:name="Target"/><w:r><w:t>LiveValue</w:t></w:r><w:bookmarkEnd w:id="7"/>"""
        val reference = """<w:r><w:fldChar w:fldCharType="begin"/></w:r>
            <w:r><w:instrText xml:space="preserve"> REF Target \h </w:instrText></w:r>
            <w:r><w:rPr><w:b/></w:rPr></w:r><w:r><w:fldChar w:fldCharType="separate"/></w:r>
            <w:r><w:t>STALE</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>"""
        val accepted = fixture(tracked = false, insertion = reference, prefix = bookmark)
        val inserted = fixture(tracked = true, insertion = reference, prefix = bookmark, utc = "2026-12-11T12:00:00Z")
        for (profile in listOf("standard", "pdfa-3b")) {
            Loader.loadPDF(support.generate(accepted, profile)).use { control ->
                Loader.loadPDF(support.generate(inserted, profile)).use { result ->
                    val printed = PDFTextStripper().getText(result).trim()
                    assertEquals(2, Regex("LiveValue").findAll(printed).count())
                    assertEquals(PDFTextStripper().getText(control).trim(), printed)
                    assertEquals(1, result.getPage(0).annotations.size)
                }
            }
        }
        val incomplete = reference.replace("""<w:r><w:fldChar w:fldCharType="end"/></w:r>""", "")
        assertThrows(GenerationException::class.java) {
            support.generate(fixture(tracked = true, insertion = incomplete, prefix = bookmark), "standard")
        }
        val url = "https://example.org/reference"
        val hyperlink = reference.replace("REF Target \\h", "HYPERLINK &quot;$url&quot;").replace("STALE", "Link label")
        Loader.loadPDF(support.generate(fixture(tracked = true, insertion = hyperlink), "standard")).use { result ->
            assertEquals("BeforeLink label after", PDFTextStripper().getText(result).trim())
            val targets = result.getPage(0).annotations.map { ((it as PDAnnotationLink).action as PDActionURI).uri }.toSet()
            assertEquals(setOf(url), targets)
        }
    }

    @Test
    fun `tracked tabs and soft breaks preserve the final layout`() {
        val insertion = """<w:r><w:tab/><w:t>Aligned</w:t><w:br w:type="textWrapping"/><w:t>Second</w:t>
            <w:cr/><w:t>Third</w:t></w:r>"""
        assertSamePdf(fixture(tracked = false, insertion = insertion), fixture(tracked = true, insertion = insertion))
        val pageBreak = insertion.replace("textWrapping", "page")
        val failure = assertThrows(GenerationException::class.java) {
            NativeWordFeatureSupport(temporary).generate(fixture(tracked = true, insertion = pageBreak), "standard")
        }
        assertEquals("w:ins", failure.diagnostics.first().sourceContext?.construct)
    }

    @Test
    fun `an inserted drawing keeps the original media and ordinary image layout`() {
        val support = NativeWordFeatureSupport(temporary)
        val accepted = support.bytes("/image-compression-states/a4/source.docx")
        val parts = PdfFixture.unzip(accepted)
        val document = parts.getValue("word/document.xml").decodeToString()
        val run = Regex("""<w:r(?:\s[^>]*)?>.*?</w:r>""", RegexOption.DOT_MATCHES_ALL).findAll(document)
            .first { "<w:drawing" in it.value }.value
        val inserted = """<w:ins w:id="7" w:author="Review" w:date="2026-12-11T12:00:00Z">$run</w:ins>"""
        val tracked = document.replaceFirst(run, inserted)
        assertSamePdf(accepted, PdfFixture.zip(parts + ("word/document.xml" to tracked.toByteArray())))
    }

    private fun assertSamePdf(accepted: ByteArray, tracked: ByteArray) {
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(accepted, "standard")).use { control ->
            Loader.loadPDF(support.generate(tracked, "standard")).use { result ->
                assertEquals(control.numberOfPages, result.numberOfPages)
                assertEquals(PDFTextStripper().getText(control), PDFTextStripper().getText(result))
                val controlRenderer = PDFRenderer(control)
                val trackedRenderer = PDFRenderer(result)
                repeat(control.numberOfPages) { page ->
                    assertImagesMatch(controlRenderer.renderImageWithDPI(page, 96f), trackedRenderer.renderImageWithDPI(page, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `an unfamiliar tracked deletion still identifies its original wrapper`() {
        val support = NativeWordFeatureSupport(temporary)
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(fixture(tracked = true, deleted = "<w:r><w:drawing/></w:r>"), "standard")
        }
        val diagnostic = failure.diagnostics.first()
        assertEquals("word/document.xml", diagnostic.part)
        assertEquals("w:del", diagnostic.sourceContext?.construct)
    }

    private fun fixture(tracked: Boolean,
                        deleted: String = "<w:r><w:rPr><w:sz w:val=\"20\"/></w:rPr><w:delText>{unclosed</w:delText></w:r>",
                        insertion: String = """<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve"> inserted text</w:t></w:r>""",
                        prefix: String = "", utc: String? = null): ByteArray {
        val attrs = """w:author="Review" w:date="2026-12-11T12:00:00Z"""" +
            (utc?.let { """ xmlns:w16du="http://schemas.microsoft.com/office/word/2023/wordml/word16du" w16du:dateUtc="$it"""" } ?: "")
        val mark = if (tracked) "<w:pPr><w:rPr><w:ins w:id=\"3\" $attrs/></w:rPr></w:pPr>" else ""
        val revision = if (tracked) "<w:del w:id=\"1\" $attrs>$deleted</w:del><w:ins w:id=\"2\" $attrs>$insertion</w:ins>" else insertion
        val body = "$mark$prefix<w:r><w:t>Before</w:t></w:r>$revision<w:r><w:t xml:space=\"preserve\"> after</w:t></w:r>"
        val parts = PdfFixture.parts()
        val document = parts.getValue("word/document.xml").decodeToString()
        parts["word/document.xml"] = document.replace(Regex("<w:p>.*?</w:p>")) { "<w:p>$body</w:p>" }.toByteArray()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        return PdfFixture.zip(parts)
    }
}
