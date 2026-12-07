package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDocument
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeBandedTableOutlineTest {
    private fun read(baseCellBorders: Boolean = false, bandColor: String? = null): PdfTable {
        val parts = partsWithCompatibilityMode(15)
        val outline = listOf("top", "left", "bottom", "right")
        fun strokes(color: String) = outline.joinToString("") { side ->
            """<w:$side w:val="single" w:sz="8" w:color="$color"/>"""
        }
        fun edges(color: String) = "<w:tcPr><w:tcBorders>${strokes(color)}</w:tcBorders></w:tcPr>"
        val policy = if (baseCellBorders) edges("245A98") else ""
        val band = bandColor?.let { """<w:tblStylePr w:type="band1Horz">${edges(it)}</w:tblStylePr>""" }.orEmpty()
        val tableStyle = """<w:style w:type="table" w:styleId="BandStroke"><w:name w:val="Band stroke"/>
            <w:tblPr><w:tblBorders>${strokes("245A98")}</w:tblBorders></w:tblPr>$policy$band</w:style>"""
        val rows = (1..4).joinToString("") { row ->
            val cells = (1..2).joinToString("") { col -> """<w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/></w:tcPr>
                <w:p><w:r><w:t>R${row}C$col</w:t></w:r></w:p></w:tc>""" }
            "<w:tr>$cells</w:tr>"
        }
        val margins = outline.joinToString("") { """<w:$it w:w="100" w:type="dxa"/>""" }
        val table = """<w:tbl><w:tblPr><w:tblStyle w:val="BandStroke"/><w:tblW w:w="4000" w:type="dxa"/>
            <w:tblLayout w:type="fixed"/><w:tblStyleRowBandSize w:val="1"/><w:tblCellMar>$margins</w:tblCellMar>
            <w:tblLook w:val="0400" w:firstRow="0" w:lastRow="0" w:firstColumn="0" w:lastColumn="0" w:noHBand="0" w:noVBand="1"/>
            </w:tblPr><w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>$rows</w:tbl>"""
        return readTable(parts, tableStyle, table).blocks.single() as PdfTable
    }

    private fun partsWithCompatibilityMode(mode: Int): MutableMap<String, ByteArray> {
        val parts = PdfFixture.parts()
        val contentTypes = "[Content_Types].xml"
        val contentType = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
        parts[contentTypes] = parts.getValue(contentTypes).decodeToString().replace("</Types>", "$contentType</Types>").toByteArray()
        val relPart = "word/_rels/document.xml.rels"
        val settingLink = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
        parts[relPart] = parts.getValue(relPart).decodeToString().replace("</Relationships>", "$settingLink</Relationships>").toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/>
            </w:compat></w:settings>""".toByteArray()
        return parts
    }

    private fun readTable(parts: MutableMap<String, ByteArray>, style: String, table: String): PdfDocument {
        val stylePart = "word/styles.xml"
        parts[stylePart] = parts.getValue(stylePart).decodeToString().replace("</w:styles>", "$style</w:styles>").toByteArray()
        val docPart = "word/document.xml"
        val defaultBody = "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r></w:p>"
        parts[docPart] = parts.getValue(docPart).decodeToString().replace(defaultBody, table).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
    }

    @Test
    fun horizontalBandsPaintAcrossRowsWithoutInventingAnInteriorVerticalLine() {
        val table = read(bandColor = "245A98")
        assertEquals(listOf(true, false, true, false), table.rows.map { it.cells.first().borders?.top != null })
        assertEquals(listOf(true, false, true, true), table.rows.map { it.cells.first().borders?.bottom != null })
        for (row in table.rows) {
            assertNotNull(row.cells.first().borders?.left)
            assertNotNull(row.cells.last().borders?.right)
            assertNull(row.cells.first().borders?.right)
            assertNull(row.cells.last().borders?.left)
        }
    }

    @Test
    fun baseCellStyleWithTheSameStrokeKeepsOnlyTheTableOutline() {
        val table = read(baseCellBorders = true)
        assertEquals(listOf(true, false, false, false), table.rows.map { it.cells.first().borders?.top != null })
        assertEquals(listOf(false, false, false, true), table.rows.map { it.cells.first().borders?.bottom != null })
        assertNull(table.rows[1].cells.first().borders?.right)
    }

    @Test
    fun conflictingBandStrokeKeepsTheDiagnostic() {
        assertThrows(NativeDocxReadException::class.java) { read(bandColor = "9A3030") }
    }

    @Test
    fun `legacy styled percentages preserve column ratios and horizontal rules`() {
        fun rule(side: String) = """<w:$side w:val="single" w:sz="8" w:color="245A98"/>"""
        val style = """<w:style w:type="table" w:styleId="BandStroke"><w:name w:val="Band stroke"/>
            <w:tblPr><w:tblBorders>${rule("top")}${rule("bottom")}</w:tblBorders></w:tblPr>
            <w:tblStylePr w:type="band1Horz"><w:tcPr>
              <w:tcBorders><w:insideH w:val="nil"/><w:insideV w:val="nil"/></w:tcBorders>
              <w:shd w:val="clear" w:color="auto" w:fill="C0E5F6"/>
            </w:tcPr></w:tblStylePr></w:style>"""
        val thinBlackRule = """<w:tcBorders><w:bottom w:val="single" w:sz="4" w:color="000000"/></w:tcBorders>"""
        fun cell(percent: Int, markup: String = "") = """<w:tc><w:tcPr><w:tcW w:w="$percent" w:type="pct"/>$markup</w:tcPr>
            <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc>"""
        fun document(firstCellWidth: Int, zeroIndent: Boolean = false, tableStyle: String = style) =
            readTable(partsWithCompatibilityMode(14), tableStyle, """
            <w:tbl><w:tblPr><w:tblStyle w:val="BandStroke"/><w:tblW w:w="5000" w:type="pct"/>
              ${if (zeroIndent) """<w:tblInd w:w="0" w:type="dxa"/>""" else ""}
              <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
              <w:tblStyleRowBandSize w:val="1"/><w:tblLook w:val="0400"/>
            </w:tblPr><w:tblGrid><w:gridCol w:w="10000"/><w:gridCol w:w="15000"/></w:tblGrid>
              <w:tr>${cell(5000, """<w:gridSpan w:val="2"/>""")}</w:tr>
              <w:tr>${cell(firstCellWidth)}${cell(3000, thinBlackRule)}</w:tr>
            </w:tbl>""")

        val model = document(2000)
        val table = model.blocks.single() as PdfTable
        val width = model.page.width - model.page.margins.left - model.page.margins.right
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(width, table.columnWidths.sum(), .001f)
        assertEquals(.4f * width, table.columnWidths.first(), .001f)
        assertEquals(2, table.rows.first().cells.single().columnSpan)
        assertEquals(PdfColor(192, 229, 246), table.rows.first().cells.single().background)
        assertNotNull(table.rows.first().cells.single().borders?.top)
        val bottom = table.rows.last().cells.last().borders?.bottom?.border
        assertEquals(.5f, bottom?.width)
        assertEquals(PdfColor(0, 0, 0), bottom?.color)
        assertNull(table.rows.last().cells.first().borders?.right)
        val overhang = document(2000, zeroIndent = true).blocks.single() as PdfTable
        assertEquals(width + 10.8f, overhang.columnWidths.sum(), .001f)
        assertEquals(-5.4f, overhang.leftIndent, .001f)
        assertEquals(5.4f, overhang.rightOverflow, .001f)
        assertThrows(NativeDocxReadException::class.java) { document(2200) }
        assertThrows(NativeDocxReadException::class.java) {
            document(2000, tableStyle = style.replace("""<w:insideH w:val="nil"/>""", rule("insideH")))
        }
    }
}
