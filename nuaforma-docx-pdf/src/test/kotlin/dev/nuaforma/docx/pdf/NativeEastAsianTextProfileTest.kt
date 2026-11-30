package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeEastAsianTextProfileTest {
    @Test
    fun `MS Gothic keeps its Word line leading and enables character wrapping in a left aligned body paragraph`() {
        val ordinary = read("MS Gothic", "left", "東京都の日本語です。")
        assertTrue(ordinary.eastAsianCharacterWrapping)
        assertEquals(3.256f, (ordinary.runs.single() as PdfTextRun).style.additionalLineLeading, .001f)

        val latin = read("MS Gothic", "left", "Reference")
        assertFalse(latin.eastAsianCharacterWrapping)
        assertEquals(3.256f, (latin.runs.single() as PdfTextRun).style.additionalLineLeading, .001f)

        assertFalse(read("MS Gothic", "both", "東京都").eastAsianCharacterWrapping)
        assertFalse(read("DejaVu Sans", "left", "東京都").eastAsianCharacterWrapping)
    }

    @Test
    fun `legacy width balancing is inactive when East Asian text contains no visible spaces`() {
        val expected = read("MS Gothic", "left", "資料、確認します。")
        val balanced = read("MS Gothic", "left", "資料、確認します。", balance = true)
        val expectedRun = expected.runs.single() as PdfTextRun
        val actualRun = balanced.runs.single() as PdfTextRun
        assertEquals(expectedRun.text, actualRun.text)
        assertEquals(expectedRun.style, actualRun.style)
        assertEquals(expected.eastAsianCharacterWrapping, balanced.eastAsianCharacterWrapping)
        for (separator in listOf(" ", "\u00A0", "\u3000")) {
            val failure = assertThrows(NativeDocxReadException::class.java) {
                read("MS Gothic", "left", "資料${separator}確認します。", balance = true)
            }
            assertEquals("word/settings.xml", failure.part)
        }
    }

    private fun read(family: String, alignment: String, sample: String, balance: Boolean = false): PdfParagraph {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("DejaVu Sans", family).toByteArray()
        val document = "word/document.xml"
        val paragraph = """<w:p><w:pPr><w:jc w:val="$alignment"/></w:pPr><w:r><w:t>$sample</w:t></w:r></w:p>"""
        parts[document] = parts.getValue(document).decodeToString()
            .replace(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL), paragraph).toByteArray()
        if (balance) {
            val types = "[Content_Types].xml"
            val relations = "word/_rels/document.xml.rels"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
            parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
                """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""").toByteArray()
            parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
                <w:balanceSingleByteDoubleByteWidth/></w:compat></w:settings>""".toByteArray()
        }
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "test" }.read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
    }
}
