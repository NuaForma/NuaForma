package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeBasicLatinFontHintTest {
    private fun read(hint: String, content: String, direction: String = ""): PdfTextRun {
        val parts = PdfFixture.parts()
        val xml = parts.getValue("word/document.xml").decodeToString()
        val fonts = """<w:rFonts w:ascii="Arial" w:hAnsi="Courier New" w:cs="Times New Roman" w:eastAsia="Calibri" w:hint="$hint"/>"""
        parts["word/document.xml"] = xml.replace("<w:b/>", fonts + direction)
            .replace("Hello {name}", content).toByteArray()
        val reader = NativeDocxReader(GenerationContext()) { family, _, _ ->
            when (family) {
                "Arial" -> "ascii"
                "Courier New" -> "highansi"
                "DejaVu Sans" -> "base"
                else -> error("Inactive font selected: $family")
            }
        }
        return reader.read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfParagraph>().single()
            .runs.filterIsInstance<PdfTextRun>().single()
    }

    @Test
    fun `ordinary Basic Latin keeps its ASCII font even when other fallback fonts are specified`() {
        for (hint in listOf("cs", "eastAsia")) {
            val run = read(hint, "Case 245, row 2!")
            assertEquals("Case 245, row 2!", run.text)
            assertEquals("ascii", run.style.fontId)
        }
    }

    @Test
    fun `standalone ASCII spaces in a body cell use their shared Latin face`() {
        fun readSpace(hint: String, highAnsi: String = "Arial", space: String = "  "): PdfTextRun {
            val parts = PdfFixture.parts()
            val xml = parts.getValue("word/document.xml").decodeToString()
            val fonts = """<w:rFonts w:ascii="Arial" w:hAnsi="$highAnsi" w:eastAsia="Calibri"$hint/>"""
            val paragraph = """<w:p><w:r><w:t>Start</w:t></w:r>
                <w:r><w:rPr>$fonts</w:rPr><w:t xml:space="preserve">$space</w:t></w:r>
                <w:r><w:t>End</w:t></w:r></w:p>"""
            val table = """<w:tbl><w:tblPr><w:tblCellMar>
                <w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/>
                </w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr>$paragraph</w:tc></w:tr></w:tbl>"""
            parts["word/document.xml"] = xml.replace(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL), table).toByteArray()
            val document = NativeDocxReader(GenerationContext()) { family, _, _ -> family.lowercase().replace(' ', '-') }
                .read(PdfFixture.zip(parts))
            return document.blocks.filterIsInstance<PdfTable>().single().rows.single().cells.single().paragraphs.single()
                .runs.filterIsInstance<PdfTextRun>().single { it.text == space }
        }

        val hint = """ w:hint="eastAsia""""
        val regular = readSpace("")
        val hinted = readSpace(hint)
        assertEquals("arial", hinted.style.fontId)
        assertEquals(regular.style, hinted.style)
        assertThrows(NativeDocxReadException::class.java) { readSpace(hint, highAnsi = "Courier New") }
        assertThrows(NativeDocxReadException::class.java) { readSpace(hint, space = "\u00A0") }
    }

    @Test
    fun `an inherited East Asian hint with one physical family retains ordinary punctuation`() {
        fun readStyle(eastAsia: String, extra: String = ""): PdfTextRun {
            val parts = PdfFixture.parts()
            val styles = parts.getValue("word/styles.xml").decodeToString()
            val fonts = """<w:rFonts w:ascii="Shared" w:hAnsi="Shared" w:cs="Shared"
                w:eastAsia="$eastAsia" w:hint="eastAsia"$extra/>"""
            parts["word/styles.xml"] = styles.replace("</w:style>", "<w:rPr>$fonts</w:rPr></w:style>").toByteArray()
            val document = parts.getValue("word/document.xml").decodeToString()
            parts["word/document.xml"] = document.replace("Hello {name}", "Café – l’été").toByteArray()
            return NativeDocxReader(GenerationContext()) { family, _, _ -> family.lowercase().replace(' ', '-') }
                .read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfParagraph>().single()
                .runs.filterIsInstance<PdfTextRun>().single()
        }
        val run = readStyle("Shared")
        assertEquals("Café – l’été", run.text)
        assertEquals("shared", run.style.fontId)
        assertThrows(NativeDocxReadException::class.java) { readStyle("Other") }
        assertThrows(NativeDocxReadException::class.java) { readStyle("Shared", """ w:asciiTheme="minorAscii"""") }
    }

    @Test
    fun `nondefault hints on other characters or forced complex-script text remain qualified separately`() {
        for (hint in listOf("cs", "eastAsia")) {
            assertThrows(NativeDocxReadException::class.java) { read(hint, "Case &#xA7;245") }
            assertThrows(NativeDocxReadException::class.java) { read(hint, "Case 245", """<w:rtl w:val="1"/>""") }
        }
        assertThrows(NativeDocxReadException::class.java) { read("unknown", "Case 245") }
    }
}
