package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeMissingTableGridStyleTest {
    @Test
    fun `a dangling Table Grid reference has no effect when the package has no table styles`() {
        val direct = read("<w:tblStyle w:val=\"TableGrid\"/>")
        val noReference = read("")
        assertEquals(noReference.columnWidths, direct.columnWidths)
        assertEquals(noReference.cellMargins, direct.cellMargins)
        assertNull(direct.border)
    }

    @Test
    fun `ambiguous dangling styles and malformed references remain errors`() {
        assertThrows(NativeDocxReadException::class.java) { read("<w:tblStyle w:val=\"Other\"/>") }
        assertThrows(NativeDocxReadException::class.java) { read("<w:tblStyle w:val=\"TableGrid\"><w:b/></w:tblStyle>") }
        assertThrows(NativeDocxReadException::class.java) {
            read("<w:tblStyle w:val=\"TableGrid\"/>",
                """<w:style w:type="table" w:styleId="Custom"><w:name w:val="Custom"/></w:style>""")
        }
    }

    private fun read(reference: String, extraStyle: String = ""): PdfTable {
        val parts = PdfFixture.parts()
        val document = "word/document.xml"
        val styles = "word/styles.xml"
        val original = parts.getValue(document).decodeToString()
        val body = """<w:tbl><w:tblPr>$reference<w:tblW w:w="2400" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="40" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="40" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2400"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="2400" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"""
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$extraStyle</w:styles>").toByteArray()
        parts[document] = (original.substringBefore("<w:body>") + "<w:body>$body<w:sectPr" +
            original.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }
}
