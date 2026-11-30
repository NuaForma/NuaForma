package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableAlignment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeCompleteCellMarginsTest {
    private fun read(partial: Boolean, nestedAlignment: String? = null, splittable: Boolean = false,
        automatic: Boolean = false, differentBorders: Boolean = false, extraParentRow: Boolean = false): PdfTable {
        val parts = PdfFixture.parts()
        val settings = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>"""
        parts["word/settings.xml"] = settings.toByteArray()
        val types = "[Content_Types].xml"
        val type = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$type</Types>").toByteArray()
        val relationships = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$link</Relationships>").toByteArray()
        val sides = mapOf("top" to 20, "right" to 80, "bottom" to 40, "left" to 60)
        val margins = sides.entries.filterNot { partial && it.key == "left" }.joinToString("") { (name, width) ->
            """<w:$name w:type="dxa" w:w="$width"/>"""
        }
        val width = if (nestedAlignment == null) """<w:tcW w:type="dxa" w:w="2000"/>""" else ""
        fun cell(color: String): String {
            val border = sides.keys.joinToString("") { name -> """<w:$name w:val="single" w:sz="4" w:color="$color"/>""" }
            return """<w:tc><w:tcPr>$width<w:tcMar>$margins</w:tcMar>
                <w:tcBorders>$border</w:tcBorders></w:tcPr><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        }
        val align = nestedAlignment?.let { """<w:jc w:val="$it"/>""" }.orEmpty()
        val layout = if (automatic) "autofit" else "fixed"
        val cells = cell("000000") + cell(if (differentBorders) "FF0000" else "000000")
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/><w:tblLayout w:type="$layout"/>$align</w:tblPr>
            <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid><w:tr>$cells</w:tr></w:tbl>"""
        val bodyTable = if (nestedAlignment == null) table else {
            val keep = if (splittable) "" else "<w:trPr><w:cantSplit/></w:trPr>"
            val hostMargins = sides.entries.joinToString("") { (name, width) ->
                """<w:$name w:type="dxa" w:w="$width"/>"""
            }
            val extraRow = if (extraParentRow)
                """<w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="6000"/></w:tcPr><w:p/></w:tc></w:tr>""" else ""
            """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="6000"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar>$hostMargins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="6000"/></w:tblGrid>
                <w:tr>$keep<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="6000"/></w:tcPr>
                <w:p><w:r><w:t>Before</w:t></w:r></w:p>$table<w:p><w:r><w:t>After</w:t></w:r></w:p></w:tc></w:tr>$extraRow</w:tbl>"""
        }
        val path = "word/document.xml"
        val paragraph = "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r></w:p>"
        parts[path] = parts.getValue(path).decodeToString().replace(paragraph, bodyTable).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }

    @Test
    fun `complete direct margins supply every bordered cell`() {
        val cells = read(partial = false).rows.single().cells
        assertEquals(listOf(PdfMargins(1f, 4f, 2f, 3f), PdfMargins(1f, 4f, 2f, 3f)), cells.map { it.margins })
        cells.forEach { assertNotNull(it.borders?.top) }
    }

    @Test
    fun `incomplete direct margins still require a table fallback`() {
        val error = assertThrows(NativeDocxReadException::class.java) { read(partial = true) }
        assertEquals("Explicit cell margins required for tables with cell borders", error.message)
    }
    @Test
    fun `fixed nested tables use saved widths and preserve alignment in non-splitting rows`() {
        for ((setting, alignment) in listOf("center" to PdfTableAlignment.CENTER, "right" to PdfTableAlignment.RIGHT)) {
            val child = read(partial = false, nestedAlignment = setting).rows.single().cells.single().blocks[1] as PdfTable
            assertEquals(alignment, child.alignment)
            assertEquals(listOf(100f, 100f), child.columnWidths)
            assertEquals(PdfMargins(1f, 4f, 2f, 3f), child.rows.single().cells.first().margins)
        }
    }

    @Test
    fun `a fixed one-row parent can contain one fixed nested table even if Word permits splitting`() {
        val row = read(partial = false, nestedAlignment = "right", splittable = true).rows.single()
        assertEquals(true, row.allowSplit)
        val nested = row.cells.single().blocks[1] as PdfTable
        assertEquals(PdfTableAlignment.RIGHT, nested.alignment)
    }

    @Test
    fun `nested tables still reject split multi-row parents at the source row`() {
        val error = assertThrows(NativeDocxReadException::class.java) {
            read(partial = false, nestedAlignment = "right", splittable = true, extraParentRow = true)
        }
        assertEquals("Nested tables require every row of the parent table to stay together", error.message)
    }

    @Test
    fun `flat modern fixed and automatic tables retain equal width borders with distinct colors`() {
        for (automatic in listOf(false, true)) {
            val table = read(partial = false, automatic = automatic, differentBorders = true)
            val borders = table.rows.single().cells.map { requireNotNull(it.borders?.top).border }
            assertEquals(listOf(PdfColor(0, 0, 0), PdfColor(255, 0, 0)), borders.map { it.color })
            assertEquals(listOf(.5f, .5f), borders.map { it.width })
        }
    }
}
