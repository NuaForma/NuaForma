package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeLegacyAnsiKerningTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `Word 2003 compatibility preserves classic ANSI pair layout`() {
        val support = NativeWordFeatureSupport(temporary)
        val text = "AVATAR WAVE AVANCE Tó WÁ ÁV"
        Loader.loadPDF(support.generate(fixture(text, 12, false), "pdfa-3b")).use { ordinary ->
            Loader.loadPDF(support.generate(fixture(text, 11, true), "pdfa-3b")).use { legacy ->
                assertEquals(text, PDFTextStripper().getText(legacy).trim())
                assertEquals(1, legacy.numberOfPages)
                assertImagesMatch(PDFRenderer(ordinary).renderImage(0), PDFRenderer(legacy).renderImage(0)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    @Test
    fun `legacy ANSI switch rejects unresolved pair selection before writing output`() {
        val support = NativeWordFeatureSupport(temporary)
        val output = ByteArrayOutputStream()
        val sources = listOf(fixture("AV ΩV", 11, true), fixture("AVATAR", 12, true, openType = true))
        for (source in sources) {
            val failure = assertThrows(GenerationException::class.java) { support.generate(source, "standard", output) }
            assertEquals(0, output.size())
            assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty().contains("Legacy ANSI kerning"))
        }
    }

    private fun fixture(text: String, mode: Int, ansi: Boolean, openType: Boolean = false): ByteArray = PdfFixture.zip(PdfFixture.parts().apply {
        val wordUri = "http://schemas.microsoft.com/office/word"
        this["word/document.xml"] = getValue("word/document.xml").decodeToString().replace("<w:b/>",
            """<w:sz w:val="32"/><w:kern w:val="16"/>""").replace("Hello {name}", text).toByteArray()
        this["word/styles.xml"] = getValue("word/styles.xml").decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        val openTypeSetting = if (openType) """<w:compatSetting w:name="enableOpenTypeFeatures" w:uri="$wordUri" w:val="1"/>""" else ""
        this["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:useAnsiKerningPairs w:val="${if (ansi) 1 else 0}"/>$openTypeSetting
            <w:compatSetting w:name="compatibilityMode" w:uri="$wordUri" w:val="$mode"/></w:compat></w:settings>""".toByteArray()
        this["word/_rels/document.xml.rels"] = getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", """<Relationship Id="settings"
                Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""")
            .toByteArray()
        this["[Content_Types].xml"] = getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", """<Override PartName="/word/settings.xml"
                ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
    })
}
