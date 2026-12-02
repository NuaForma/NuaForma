package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeMissingThemeFontsTest {
    @Test
    fun `Word theme references without a theme part use the built-in Latin font scheme`() {
        val runs = read("majorAscii", "minorHAnsi", "Plain text").runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("Aptos-Display", "Aptos", "Arial"), runs.map { it.style.fontId })
    }

    @Test
    fun `a missing theme does not infer a script font or an unknown theme role`() {
        for ((key, text) in listOf("majorEastAsia" to "Default", "unexpectedRole" to "Default", "majorAscii" to "東")) {
            assertThrows(NativeDocxReadException::class.java) { read(key, key, text) }
        }
    }

    private fun read(ascii: String, highAnsi: String, text: String): PdfParagraph {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val runs = """
            <w:r><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:asciiTheme="$ascii" w:hAnsiTheme="$highAnsi"/></w:rPr>
                <w:t xml:space="preserve">$text é</w:t></w:r>
            <w:r><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial"/></w:rPr><w:t>Direct</w:t></w:r>
        """.trimIndent()
        parts[part] = (original.substringBefore("<w:body>") + "<w:body><w:p>$runs</w:p><w:sectPr" +
            original.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { family, _, _ -> family.replace(' ', '-') }
            .read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
    }
}
