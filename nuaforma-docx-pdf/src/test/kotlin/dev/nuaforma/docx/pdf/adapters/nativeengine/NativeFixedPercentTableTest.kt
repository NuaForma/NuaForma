package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeFixedPercentTableTest {
    @Test
    fun `fixed percentage widths retain the saved grid when every physical preference agrees`() {
        val table = read("2500")
        val control = read("4680", "dxa")
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(listOf(120f, 114f), table.columnWidths)
        assertEquals(control.columnWidths, table.columnWidths)
        assertEquals(table.columnWidths, read("50%").columnWidths)
        assertEquals(table.columnWidths, read("2500", indent = 0).columnWidths)
    }

    @Test
    fun `conflicting widths and unqualified legacy fixed percentage tables remain explicit errors`() {
        for (invalid in listOf(
            { read("3000") }, { read("2500", cellWidth = 2100) }, { read("2500", compatibility = "12") },
            { read("2500", indent = 80) },
        )) {
            val failure = assertThrows(NativeDocxReadException::class.java) { invalid() }
            assertEquals("A fixed percentage table requires a complete grid matching its physical text width", failure.message)
        }
    }

    private fun read(width: String, kind: String = "pct", cellWidth: Int = 2280, compatibility: String = "15",
        indent: Int? = null): PdfTable {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val manifest = "[Content_Types].xml"
        val rels = "word/_rels/document.xml.rels"
        val contentType = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
        val relationship = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
        parts[manifest] = parts.getValue(manifest).decodeToString().replace("</Types>", "$contentType</Types>").toByteArray()
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>", "$relationship</Relationships>").toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$compatibility"/>
            </w:compat></w:settings>""".toByteArray()

        fun cell(value: Int) = """<w:tc><w:tcPr><w:tcW w:w="$value" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        val indentation = indent?.let { """<w:tblInd w:w="$it" w:type="dxa"/>""" }.orEmpty()
        val body = """<w:tbl><w:tblPr><w:tblW w:w="$width" w:type="$kind"/>$indentation<w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="2280"/></w:tblGrid>
            <w:tr>${cell(2400)}${cell(2280)}</w:tr><w:tr>${cell(2400)}${cell(cellWidth)}</w:tr></w:tbl>"""
        parts[part] = (original.substringBefore("<w:body>") + "<w:body>$body<w:sectPr" + original.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }
}
