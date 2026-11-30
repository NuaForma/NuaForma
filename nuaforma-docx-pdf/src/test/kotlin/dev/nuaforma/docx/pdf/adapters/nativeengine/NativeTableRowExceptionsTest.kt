package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableAlignment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeTableRowExceptionsTest {

    @Test
    fun `a shorter final spanning preference keeps the fixed grid and its row border`() {
        val table = read(1200)
        assertEquals(listOf(90f, 60f), table.columnWidths)
        val merged = table.rows.last().cells.single()
        assertEquals(2, merged.columnSpan)
        assertEquals(1f, merged.borders?.top?.border?.width)
        assertNotEquals(table.rows.first().cells.first().borders?.top, merged.borders?.top)
    }

    @Test
    fun `a wider last span and a conflicting grid or competing cell border remain unsupported`() {
        assertThrows(NativeDocxReadException::class.java) { read(3200) }
        assertThrows(NativeDocxReadException::class.java) { read(1200, firstWidth = 1700) }
        assertThrows(NativeDocxReadException::class.java) { read(1200, competing = true) }
    }

    @Test
    fun `an automatic grid retains a matching saved omission before a merged row`() {
        val table = read(3000, automatic = true, omitFirstEnd = true)
        assertEquals(listOf(90f, 60f), table.columnWidths)
        assertEquals(1, table.rows.first().omittedTrailingColumns)
        assertEquals(150f, table.rows.last().cells.single().preferredWidth?.points)
        assertThrows(NativeDocxReadException::class.java) { read(1200, automatic = true, omitFirstEnd = true) }
    }

    @Test
    fun `only a complete modern centered automatic grid retains an inactive left row justification`() {
        fun readRow(justification: String, centered: Boolean = true, width: Int = 1800, layout: String = "autofit"): PdfTable {
            val parts = PdfFixture.parts()
            val part = "word/document.xml"
            val original = parts.getValue(part).decodeToString()
            val settings = "word/settings.xml"
            val compat = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
            parts[settings] = """<w:settings xmlns:w="${PdfFixture.W}">$compat</w:settings>""".toByteArray()
            val manifest = "[Content_Types].xml"
            val rels = "word/_rels/document.xml.rels"
            val contentType = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
            val relationship = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
            parts[manifest] = parts.getValue(manifest).decodeToString().replace("</Types>", "$contentType</Types>").toByteArray()
            parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>", "$relationship</Relationships>").toByteArray()
            fun cell(value: Int) =
                """<w:tc><w:tcPr><w:tcW w:w="$value" w:type="dxa"/></w:tcPr><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
            val alignment = if (centered) "center" else "left"
            val body = """
                <w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:jc w:val="$alignment"/><w:tblLayout w:type="$layout"/>
                  <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
                    <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr>${cell(1800)}${cell(1200)}</w:tr>
                  <w:tr><w:tblPrEx><w:jc w:val="$justification"/></w:tblPrEx>${cell(width)}${cell(1200)}</w:tr>
                </w:tbl>
            """.trimIndent()
            parts[part] = (original.substringBefore("<w:body>") + "<w:body>$body<w:sectPr" + original.substringAfter("<w:sectPr")).toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
                .read(PdfFixture.zip(parts)).blocks.single() as PdfTable
        }

        val table = readRow("left")
        assertEquals(PdfTableAlignment.CENTER, table.alignment)
        assertEquals(listOf(90f, 60f), table.columnWidths)
        assertEquals(listOf(2, 2), table.rows.map { it.cells.size })
        assertThrows(NativeDocxReadException::class.java) { readRow("right") }
        assertThrows(NativeDocxReadException::class.java) { readRow("left", centered = false) }
        assertThrows(NativeDocxReadException::class.java) { readRow("left", width = 1795) }
        assertThrows(NativeDocxReadException::class.java) { readRow("left", layout = "fixed") }
        assertThrows(NativeDocxReadException::class.java) { readRow("left\" extra=\"1") }
    }

    private fun read(
        lastWidth: Int,
        firstWidth: Int = 1800,
        competing: Boolean = false,
        automatic: Boolean = false,
        omitFirstEnd: Boolean = false,
    ): PdfTable {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        fun borders(size: Int, color: String) = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            .joinToString("") { """<w:$it w:val="single" w:sz="$size" w:color="$color"/>""" }
        fun cell(width: Int, name: String, extra: String = "") =
            """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$extra</w:tcPr><w:p><w:r><w:t>$name</w:t></w:r></w:p></w:tc>"""
        val direct = if (competing) """<w:tcBorders><w:top w:val="single" w:sz="4"/></w:tcBorders>""" else ""
        val merged = cell(lastWidth, "Merged", """<w:gridSpan w:val="2"/>$direct""")
        val layout = if (automatic) "autofit" else "fixed"
        val firstRowProperties = if (omitFirstEnd)
            """<w:trPr><w:gridAfter w:val="1"/><w:wAfter w:w="1200" w:type="dxa"/></w:trPr>""" else ""
        val right = if (omitFirstEnd) "" else cell(1200, "Right")
        val body = """
            <w:tbl>
              <w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders>${borders(4, "0080C0")}</w:tblBorders>
                <w:tblLayout w:type="$layout"/>
                <w:tblCellMar><w:top w:w="80" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
                  <w:bottom w:w="80" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar>
              </w:tblPr>
              <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1200"/></w:tblGrid>
              <w:tr>$firstRowProperties${cell(firstWidth, "Left")}$right</w:tr>
              <w:tr><w:tblPrEx><w:tblBorders>${borders(8, "000000")}</w:tblBorders></w:tblPrEx>$merged</w:tr>
            </w:tbl>
        """.trimIndent()
        val source = original.substringBefore("<w:body>") + "<w:body>$body<w:sectPr" + original.substringAfter("<w:sectPr")
        parts[part] = source.toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }
}
