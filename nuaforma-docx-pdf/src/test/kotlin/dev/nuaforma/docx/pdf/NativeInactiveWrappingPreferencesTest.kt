package dev.nuaforma.docx.pdf

import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeInactiveWrappingPreferencesTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `inactive indentation and track bottom preferences preserve PDF text and pixels`() {
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(fixture(""), "pdfa-3b")).use { ordinary ->
            Loader.loadPDF(support.generate(fixture(
                """<w:doNotSuppressIndentation/>
                    <w:compatSetting w:name="allowHyphenationAtTrackBottom" w:uri="http://schemas.microsoft.com/office/word" w:val="1"/>""",
            ), "pdfa-3b")).use { withPreferences ->
                val expectedText = PDFTextStripper().getText(ordinary)
                assertEquals("Visible indented text", expectedText.trim())
                assertEquals(expectedText, PDFTextStripper().getText(withPreferences))
                assertEquals(1, ordinary.numberOfPages)
                assertEquals(ordinary.numberOfPages, withPreferences.numberOfPages)
                assertImagesMatch(PDFRenderer(ordinary).renderImage(0), PDFRenderer(withPreferences).renderImage(0)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    private fun fixture(flags: String): ByteArray = PdfFixture.zip(PdfFixture.parts().apply {
        this["word/document.xml"] = getValue("word/document.xml").decodeToString()
            .replace("Hello {name}", "Visible indented text")
            .replace("<w:p>", """<w:p><w:pPr><w:ind w:left="720"/></w:pPr>""").toByteArray()
        this["word/styles.xml"] = getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        this["word/settings.xml"] =
            """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>$flags</w:compat></w:settings>""".toByteArray()
        this["word/_rels/document.xml.rels"] = getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", """<Relationship Id="settings" Type="$office/settings" Target="settings.xml"/></Relationships>""")
            .toByteArray()
        this["[Content_Types].xml"] = getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""")
            .toByteArray()
    })

    private companion object {
        const val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    }
}
