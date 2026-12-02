package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativePageBandTableRuleTest {
    @Test
    fun `a single inherited footer rule retains its saved column width`() {
        val block = read(rule("top"))
        assertEquals(PdfTableWidthPolicy.FIXED, block.widthPolicy)
        assertEquals(listOf(252f), block.columnWidths)
        val borders = requireNotNull(block.rows.single().cells.single().borders)
        assertNotNull(borders.top)
        assertEquals(.5f, borders.top?.border?.width)
        assertNull(borders.left)
        assertNull(borders.right)
        assertNull(borders.bottom)
    }

    @Test
    fun `a sparse footer rule on the other side still fails with a source diagnostic`() {
        val error = assertThrows(NativeDocxReadException::class.java) { read(rule("bottom")) }
        assertEquals("word/styles.xml", error.part)
    }

    @Test
    fun `flat automatic footer cells preserve the top rule and literal unbound note labels`() {
        for (marker in listOf("footnoteRef", "endnoteRef")) {
            val table = read(rule("top"), listOf(4200, 0, 4200), "<w:$marker/>")
            assertEquals(PdfTableWidthPolicy.AUTO_FIT, table.widthPolicy)
            assertEquals(listOf(210f, 25f, 195f), table.columnWidths)
            assertEquals(3, table.rows.single().cells.size)
            val cell = table.rows.single().cells.first()
            assertEquals(.5f, cell.borders?.top?.border?.width)
            assertNull(cell.borders?.bottom)
            val paragraph = cell.blocks.single() as PdfParagraph
            assertEquals(listOf("Footer", "1"), paragraph.runs.filterIsInstance<PdfTextRun>().map { it.text })
        }
        val error = assertThrows(NativeDocxReadException::class.java) {
            read(rule("top"), listOf(4200, 0, 4200), """<w:footnoteReference w:id="1"/>""")
        }
        assertEquals("word/footer1.xml", error.part)
    }

    @Test
    fun `matching direct top rules in flat page band cells preserve the inherited rule`() {
        val widths = listOf(4200, 500, 3900)
        val bottom = """<w:bottom w:val="nil"/>"""
        val inheritedBottom = "<w:tcPr><w:tcBorders>${rule("bottom")}</w:tcBorders></w:tcPr>"
        val control = read(rule("top"), widths, directEdges = bottom, styleCellProperties = inheritedBottom)
        val subject = read(rule("top"), widths, directEdges = rule("top") + bottom, styleCellProperties = inheritedBottom)
        assertEquals(control.columnWidths, subject.columnWidths)
        assertEquals(control.rows.single().cells.map { it.borders?.top?.border },
            subject.rows.single().cells.map { it.borders?.top?.border })
        assertEquals(control.rows.single().cells.map { it.borders?.bottom },
            subject.rows.single().cells.map { it.borders?.bottom })
        assertThrows(NativeDocxReadException::class.java) {
            read(rule("top"), widths, directEdges = rule("top").replace("000000", "225588") + bottom)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read(rule("top"), widths, directEdges = rule("top") + rule("left") + bottom)
        }
    }

    @Test
    fun `nil cell edges and a complete row exception suppress the whole inherited footer grid`() {
        val sides = listOf("top", "left", "bottom", "right")
        val all = sides + listOf("insideH", "insideV")
        val inherited = all.joinToString("") { rule(it) }
        val cell = sides.joinToString("") { """<w:$it w:val="nil"/>""" }
        val row = all.joinToString("") { """<w:$it w:val="none" w:sz="0"/>""" }
        fun extraRow(edges: String) = """<w:tr><w:tblPrEx><w:tblBorders>$edges</w:tblBorders></w:tblPrEx>
            <w:tc><w:tcPr><w:tcW w:w="8600" w:type="dxa"/><w:gridSpan w:val="3"/></w:tcPr>
                <w:p><w:r><w:t>Spanning footer cell</w:t></w:r></w:p></w:tc></w:tr>"""

        val table = read(inherited, listOf(4200, 500, 3900), directEdges = cell, extraRow = extraRow(row))
        assertNull(table.border)
        assertEquals(3, table.rows.last().cells.single().columnSpan)
        assertTrue(table.rows.flatMap { it.cells }.none { it.borders != null })
        assertThrows(NativeDocxReadException::class.java) {
            read(inherited, listOf(4200, 500, 3900), directEdges = cell.replace("nil", "none"), extraRow = extraRow(row))
        }
        assertThrows(NativeDocxReadException::class.java) {
            read(inherited, listOf(4200, 500, 3900), directEdges = cell, extraRow = extraRow(row.replace("""<w:insideV w:val="none" w:sz="0"/>""", "")))
        }
    }

    @Test
    fun `fixed page band retains saved final cell width corroborated by the full span`() {
        val fullSpan = """<w:tr><w:tc><w:tcPr><w:tcW w:w="8600" w:type="dxa"/><w:gridSpan w:val="3"/></w:tcPr>
            <w:p><w:r><w:t>Spanning footer cell</w:t></w:r></w:p></w:tc></w:tr>"""

        for (finalWidth in listOf(3900, 3899, 3897)) {
            val table = read("", listOf(4200, 500, finalWidth), extraRow = fullSpan, fixed = true)
            assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
            assertEquals(listOf(210f, 25f, 195f), table.columnWidths)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("", listOf(4200, 500, 3896), extraRow = fullSpan, fixed = true)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("", listOf(4200, 499, 3900), extraRow = fullSpan, fixed = true)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("", listOf(4200, 500, 3899), fixed = true)
        }
    }

    private fun read(border: String, preferences: List<Int> = listOf(5040), marker: String = "",
        directEdges: String = "", styleCellProperties: String = "", extraRow: String = "", fixed: Boolean = false,
    ): PdfTable {
        val parts = PdfFixture.parts()
        val path = "word/document.xml"
        val rels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val kinds = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        parts[path] = parts.getValue(path).decodeToString().replace("<w:sectPr>",
            """<w:sectPr><w:footerReference xmlns:r="$rels" w:type="default" r:id="footer"/>""")
            .replace("<w:pgMar ", """<w:pgMar w:header="0" w:footer="720" """).toByteArray()
        val relations = "word/_rels/document.xml.rels"
        parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
            """<Relationship Id="footer" Type="$rels/footer" Target="footer1.xml"/>""" +
                """<Relationship Id="settings" Type="$rels/settings" Target="settings.xml"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/word/footer1.xml" ContentType="$kinds.footer+xml"/>""" +
                """<Override PartName="/word/settings.xml" ContentType="$kinds.settings+xml"/></Types>""").toByteArray()
        val w = PdfFixture.W
        parts["word/settings.xml"] = """<w:settings xmlns:w="$w"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>""".toByteArray()
        val columns = if (preferences.size == 1) listOf(5040) else listOf(4200, 500, 3900)
        val grid = columns.joinToString("") { """<w:gridCol w:w="$it"/>""" }
        val cells = preferences.mapIndexed { index, width ->
            val note = marker.takeIf { index == 0 }.orEmpty()
            val after = if (note.isEmpty()) "" else """<w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr>$note</w:r>"""
            val edges = if (directEdges.isEmpty()) "" else "<w:tcBorders>$directEdges</w:tcBorders>"
            """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$edges</w:tcPr>
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="exact" w:after="0"/></w:pPr>
                <w:r><w:t>Footer</w:t></w:r>$after</w:p></w:tc>"""
        }.joinToString("")
        val layout = if (fixed) """<w:tblLayout w:type="fixed"/>""" else ""
        parts["word/footer1.xml"] = """<w:ftr xmlns:w="$w"><w:tbl><w:tblPr><w:tblStyle w:val="FooterRule"/>
            <w:tblW w:type="auto" w:w="0"/>$layout
            <w:tblCellMar><w:top w:type="dxa" w:w="0"/><w:left w:type="dxa" w:w="108"/>
            <w:bottom w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar>
            </w:tblPr><w:tblGrid>$grid</w:tblGrid><w:tr>$cells</w:tr>$extraRow</w:tbl></w:ftr>""".toByteArray()
        val style = """<w:style w:type="table" w:styleId="FooterRule"><w:name w:val="Footer Rule"/>
            <w:tblPr><w:tblBorders>$border</w:tblBorders></w:tblPr>$styleCellProperties</w:style>"""
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", style + "</w:styles>").toByteArray()
        val source = PdfFixture.zip(parts)
        val result = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
        return requireNotNull(result.pageSequences.single().flow?.footer).blocks.single() as PdfTable
    }

    private fun rule(side: String) = """<w:$side w:val="single" w:sz="4" w:color="000000"/>"""
}
