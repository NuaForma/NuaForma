package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativePageBandOpenSidesTableTest {
    @Test
    fun `fixed page band grid retains its horizontal and internal strokes with a small right overhang`() {
        val table = read()
        assertEquals(listOf(120f, 60f), table.columnWidths)
        assertEquals(2f, table.rightOverflow)
        val (left, right) = table.rows.single().cells.map { requireNotNull(it.borders) }
        assertNull(left.left)
        assertNull(right.right)
        assertNotNull(left.top)
        assertEquals(left.top, right.top)
        assertNotNull(left.bottom)
        assertNotNull(left.right)
        assertEquals(left.right, right.left)
    }

    @Test
    fun `a conflicting right-band stroke width rejects`() {
        assertThrows(NativeDocxReadException::class.java) { read(innerWidth = 8) }
    }

    private fun read(innerWidth: Int = 4): PdfTable {
        val w = PdfFixture.W
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val mime = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        val parts = PdfFixture.parts()
        val manifest = "[Content_Types].xml"
        val additions = """<Override PartName="/word/header1.xml" ContentType="$mime.header+xml"/>
            <Override PartName="/word/settings.xml" ContentType="$mime.settings+xml"/>"""
        parts[manifest] = parts.getValue(manifest).decodeToString().replace("</Types>", "$additions</Types>").toByteArray()
        val rels = "word/_rels/document.xml.rels"
        val relationships = """<Relationship Id="header" Type="$office/header" Target="header1.xml"/>
            <Relationship Id="settings" Type="$office/settings" Target="settings.xml"/>"""
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>", "$relationships</Relationships>").toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="$w"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>""".toByteArray()
        parts["word/document.xml"] = """<w:document xmlns:w="$w" xmlns:r="$office"><w:body>
            <w:p><w:r><w:t>Body</w:t></w:r></w:p><w:sectPr><w:headerReference w:type="default" r:id="header"/>
            <w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="180"/>
            </w:sectPr></w:body></w:document>""".toByteArray()
        fun cell(width: Int) = """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>Header cell</w:t></w:r></w:p></w:tc>"""
        parts["word/header1.xml"] = """<w:hdr xmlns:w="$w"><w:tbl><w:tblPr>
            <w:tblW w:w="3600" w:type="dxa"/><w:tblInd w:w="5800" w:type="dxa"/><w:tblBorders>
            <w:top w:val="single" w:sz="4" w:color="000000"/><w:bottom w:val="single" w:sz="4" w:color="000000"/>
            <w:insideV w:val="single" w:sz="$innerWidth" w:color="000000"/></w:tblBorders>
            <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="40" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="40" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="1200"/></w:tblGrid>
            <w:tr>${cell(2400)}${cell(1200)}</w:tr></w:tbl></w:hdr>""".toByteArray()
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        return model.flow?.header?.blocks?.single() as PdfTable
    }
}
