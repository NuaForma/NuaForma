package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeMinimalDocxTest {
    private val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    @Test
    fun `a minimal package uses Word paragraph defaults and retains explicit formatting`() {
        val blocks = read(
            """<w:p><w:r><w:t>Implicit defaults</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:after="240" w:line="240" w:lineRule="auto"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Liberation Sans"/><w:b/><w:sz w:val="20"/></w:rPr>
                <w:t>Direct formatting</w:t></w:r></w:p>"""
        ).blocks.map { it as PdfParagraph }

        assertEquals(8f, blocks[0].spaceAfter)
        assertEquals(278f / 240f, blocks[0].format.automaticLineSpacing?.multiple)
        val defaultText = blocks[0].runs.single() as PdfTextRun
        assertEquals("Aptos-regular", defaultText.style.fontId)
        assertEquals(12f, defaultText.style.size)

        assertEquals(12f, blocks[1].spaceAfter)
        assertEquals(1f, blocks[1].format.automaticLineSpacing?.multiple)
        val directText = blocks[1].runs.single() as PdfTextRun
        assertEquals("Liberation-Sans-bold", directText.style.fontId)
        assertEquals(10f, directText.style.size)
    }

    @Test
    fun `absent parts cannot stand in for referenced styles or hyperlinks`() {
        for ((contents, reason) in listOf(
            """<w:pPr><w:pStyle w:val="Missing"/></w:pPr><w:r><w:t>Styled</w:t></w:r>""" to "Unknown style",
            """<w:hyperlink r:id="missing"><w:r><w:t>Link</w:t></w:r></w:hyperlink>""" to "Missing hyperlink relationship",
        )) {
            val failure = assertThrows(NativeDocxReadException::class.java) { read("<w:p>$contents</w:p>") }
            assertEquals(reason, failure.message)
        }
    }

    @Test
    fun `a gridless simple table can use only consistent physical widths`() {
        fun cell(width: Int) = """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        fun table(lastWidth: Int) = """<w:tbl><w:tblPr/>
            <w:tr>${cell(2400)}${cell(1200)}</w:tr>
            <w:tr>${cell(2400)}${cell(lastWidth)}</w:tr></w:tbl>"""

        assertEquals(listOf(120f, 60f), (read(table(1200)).blocks.single() as PdfTable).columnWidths)
        val failure = assertThrows(NativeDocxReadException::class.java) { read(table(1800)) }
        assertEquals("A missing table grid requires consistent physical cell widths", failure.message)
    }

    private fun read(paragraphs: String) = NativeDocxReader(GenerationContext()) { family, bold, _ ->
        "${family.replace(' ', '-')}-${if (bold) "bold" else "regular"}"
    }.read(PdfFixture.zip(minimal(paragraphs)))

    private fun minimal(paragraphs: String): Map<String, ByteArray> {
        val standard = PdfFixture.parts()
        val types = standard.getValue("[Content_Types].xml").decodeToString()
            .replace(Regex("""<Override PartName="/word/styles\.xml"[^>]+/>"""), "")
        val document = """<w:document xmlns:w="${PdfFixture.W}" xmlns:r="$relationships"><w:body>
            $paragraphs
            <w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
            <w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/></w:sectPr>
            </w:body></w:document>""".toByteArray()
        return mapOf("[Content_Types].xml" to types.toByteArray(), "_rels/.rels" to standard.getValue("_rels/.rels"),
            "word/document.xml" to document)
    }
}
