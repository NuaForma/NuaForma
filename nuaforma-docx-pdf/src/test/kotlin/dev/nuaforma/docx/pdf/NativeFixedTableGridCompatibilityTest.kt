package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeFixedTableGridCompatibilityTest {

    @Test
    fun `missing widths retain the saved fixed grid including fractional source columns`() {
        val consistent = row(cell("840"), cell("420"))
        val missing = row(cell(null), cell(null))
        val mixed = row(cell(null), cell("420"))
        for (cells in listOf(consistent, missing, mixed)) {
            val table = read(table("1260", listOf("840", "420"), cells))
            assertEquals(listOf(42f, 21f), table.columnWidths)
            assertEquals(2, table.rows.single().cells.size)
        }
        val fractional = read(table("5120", listOf("1740.8", "3379.2"), missing))
        assertEquals(listOf(87f, 168.95f), fractional.columnWidths)
        assertThrows(NativeDocxReadException::class.java) { read(table("5122", listOf("1740.8", "3379.2"), missing)) }
        assertThrows(NativeDocxReadException::class.java) { read(table("1260", listOf("840", "420"), row(cell("900"), cell(null)))) }
    }

    @Test
    fun `a qualified bottom rule stops at omitted grid slots`() {
        val grid = listOf("1600", "1600", "1600")
        val first = row(cell("1600"), cell("1600"), cell("1600"))
        val lower = row(cell("1600"), cell("1600"), trailing = true)
        val lowerRule = """<w:bottom w:val="single" w:sz="4" w:color="124578"/>"""
        val recognized = read(table("4800", grid, first + lower, lowerRule))
        val last = recognized.rows.last()
        assertEquals(1, last.omittedTrailingColumns)
        assertEquals(2, last.cells.size)
        for (cell in last.cells) {
            val edges = requireNotNull(cell.borders)
            assertNotNull(edges.bottom)
            assertNull(edges.right)
        }
        val unsupported = lowerRule + lowerRule.replace("bottom", "top")
        assertThrows(NativeDocxReadException::class.java) { read(table("4800", grid, first + lower, unsupported)) }
    }

    @Test
    fun `the saved fixed grid can resolve complete cell preferences corroborated by proportional scaling`() {
        val full = row(cell("6000", span = 3))
        val first = row(cell("2500"), cell("1900"), cell("1600"))
        val second = row(cell("2000"), cell("2000"), cell("1800"))
        val grid = listOf("2381", "1905", "1714")
        for (middle in listOf(first + second, second + first)) {
            val table = read(table("6000", grid, full + middle + full))
            assertEquals(listOf(119.05f, 95.25f, 85.7f), table.columnWidths)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read(table("6000", listOf("2000", "2100", "1900"), full + first + second + full))
        }
        assertThrows(NativeDocxReadException::class.java) { read(table("6000", grid, full + first + first + full)) }
    }

    private fun cell(width: String?, span: Int = 1): String {
        val declared = width?.let { """<w:tcW w:type="dxa" w:w="$it"/>""" }.orEmpty()
        val columns = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
        return "<w:tc><w:tcPr>$declared$columns</w:tcPr><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc>"
    }

    private fun row(vararg cells: String, trailing: Boolean = false): String {
        val omitted = if (trailing) """<w:trPr><w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="1600"/></w:trPr>""" else ""
        return "<w:tr>$omitted" + cells.joinToString("") + "</w:tr>"
    }

    private fun table(total: String, widths: List<String>, rows: String, rule: String = ""): String {
        val borders = if (rule.isEmpty()) "" else "<w:tblBorders>$rule</w:tblBorders>"
        val grid = widths.joinToString("") { """<w:gridCol w:w="$it"/>""" }
        return """<w:tbl><w:tblPr><w:tblW w:w="$total" w:type="dxa"/>$borders<w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/>
                <w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
            </w:tblPr><w:tblGrid>$grid</w:tblGrid>$rows</w:tbl>""".trimIndent()
    }

    private fun read(table: String): PdfTable {
        val parts = PdfFixture.parts()
        val document = "word/document.xml"
        parts[document] = parts.getValue(document).decodeToString().replace("<w:body>", "<w:body>$table").toByteArray()
        val rels = "word/_rels/document.xml.rels"
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>""".toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            .pageSequences.single().blocks.filterIsInstance<PdfTable>().single()
    }
}
