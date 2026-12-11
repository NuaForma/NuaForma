package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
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
            Loader.loadPDF(support.generate(fixture(tracked = true), "standard")).use { tracked ->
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
                        deleted: String = "<w:r><w:rPr><w:sz w:val=\"20\"/></w:rPr><w:delText>{unclosed</w:delText></w:r>"): ByteArray {
        val attrs = """w:author="Review" w:date="2026-12-11T12:00:00Z""""
        val inserted = """<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve"> inserted text</w:t></w:r>"""
        val mark = if (tracked) "<w:pPr><w:rPr><w:ins w:id=\"3\" $attrs/></w:rPr></w:pPr>" else ""
        val revision = if (tracked) "<w:del w:id=\"1\" $attrs>$deleted</w:del><w:ins w:id=\"2\" $attrs>$inserted</w:ins>" else inserted
        val body = "$mark<w:r><w:t>Before</w:t></w:r>$revision<w:r><w:t xml:space=\"preserve\"> after</w:t></w:r>"
        val parts = PdfFixture.parts()
        val document = parts.getValue("word/document.xml").decodeToString()
        parts["word/document.xml"] = document.replace(Regex("<w:p>.*?</w:p>"), "<w:p>$body</w:p>").toByteArray()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        return PdfFixture.zip(parts)
    }
}
