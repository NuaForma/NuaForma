package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeComboBoxControlTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `an unbound combo box prints its saved text including a visible placeholder`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((text, marker) in listOf("Stored choice" to "", "Choose here" to "<w:showingPlcHdr/>")) {
            val bytes = support.generate(source(control(text, marker)), "standard")
            Loader.loadPDF(bytes).use { pdf ->
                val displayed = PDFTextStripper().getText(pdf).trim()
                assertEquals("BEFORE $text AFTER", displayed)
                assertEquals(1, pdf.numberOfPages)
            }
        }
    }

    @Test
    fun `bindings malformed flags and nontext content remain unsupported`() {
        val support = NativeWordFeatureSupport(temporary)
        val good = control("Stored choice", "")
        for (invalid in listOf(
            good.replace("<w:comboBox", "<w:dataBinding w:xpath=\"/root\"/><w:comboBox"),
            good.replace("<w:comboBox", "<w:showingPlcHdr w:val=\"maybe\"/><w:comboBox"),
            good.replace("</w:t>", "</w:t><w:br/>"),
        )) {
            val output = ByteArrayOutputStream()
            val failure = assertThrows(GenerationException::class.java) { support.generate(source(invalid), "standard", output) }
            assertEquals(0, output.size())
            val diagnostic = failure.diagnostics.single()
            assertEquals("word/document.xml", diagnostic.part)
            assertTrue(diagnostic.sourceContext?.path.orEmpty().contains("sdt"))
        }
    }

    private fun control(text: String, marker: String) = """<w:sdt><w:sdtPr><w:rPr><w:rFonts w:cstheme="minorHAnsi"/>
        <w:sz w:val="24"/><w:szCs w:val="24"/></w:rPr><w:id w:val="472"/>$marker
        <w:comboBox w:lastValue="active"><w:listItem w:displayText="Unprinted list label" w:value="active"/></w:comboBox>
        </w:sdtPr><w:sdtEndPr/><w:sdtContent><w:r w:rsidR="00F00001"><w:rPr><w:b/></w:rPr><w:t>$text</w:t></w:r></w:sdtContent></w:sdt>"""

    private fun source(control: String): ByteArray {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val document = parts.getValue(name).decodeToString()
        val paragraph = """<w:p><w:r><w:t xml:space="preserve">BEFORE </w:t></w:r>$control
            <w:r><w:t xml:space="preserve"> AFTER</w:t></w:r></w:p>"""
        parts[name] = document.replace(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL), paragraph).toByteArray()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        return PdfFixture.zip(parts)
    }
}
