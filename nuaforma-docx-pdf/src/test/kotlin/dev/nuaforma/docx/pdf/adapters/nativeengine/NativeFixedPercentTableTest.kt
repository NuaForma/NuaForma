package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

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
    fun `fixed percentage cells fit a saved grid within the table edges`() {
        fun grid(xml: String) = xml.replace("""<w:gridCol w:w="2400"/>""", """<w:gridCol w:w="2390"/>""")
            .replace("""<w:gridCol w:w="2280"/>""", """<w:gridCol w:w="2270"/>""")
        val flat = read("2500", percentCells = true, editTable = ::grid)
        val sides = """<w:tcBorders><w:left w:val="single" w:sz="8" w:color="FFFFFF"/>
            <w:right w:val="single" w:sz="8" w:color="FFFFFF"/></w:tcBorders>"""
        val bordered = read("2500", percentCells = true) { grid(it).replace("</w:tcPr>", "$sides</w:tcPr>") }
        val repeating = read("2500", percentCells = true) {
            grid(it).replace("</w:tcPr>", "$sides</w:tcPr>")
                .replaceFirst("<w:tr>", """<w:tr><w:trPr><w:tblHeader/></w:trPr>""")
        }

        assertEquals(234f, flat.columnWidths.sum(), .01f)
        assertEquals(0f, flat.leftIndent, .01f)
        assertEquals(listOf(119.5f, 113.5f), bordered.columnWidths)
        assertEquals(.5f, bordered.leftIndent, .01f)
        assertEquals(1, repeating.repeatedHeaderRows)
        assertEquals(bordered.columnWidths, repeating.columnWidths)
        assertEquals(233f, requireNotNull(repeating.preferredWidth?.points), .01f)
        assertThrows(NativeDocxReadException::class.java) {
            read("2500", percentCells = true) { grid(it).replace("""<w:gridCol w:w="2390"/>""", """<w:gridCol w:w="2360"/>""") }
        }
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

    @Test
    fun `a physically bound positive-indent table can retain its saved columns into the right margin`() {
        val auto = read("4680", "dxa", indent = 80, automatic = true, narrowPage = true)
        val fixed = read("4680", "dxa", indent = 80, narrowPage = true)
        assertEquals(PdfTableWidthPolicy.FIXED, auto.widthPolicy)
        assertEquals(fixed.columnWidths, auto.columnWidths)
        assertEquals(fixed.rightOverflow, auto.rightOverflow, .01f)
        assertEquals(18f, auto.rightOverflow, .01f)
        assertEquals(PdfTableWidthPolicy.AUTO_FIT, read("4680", "dxa", cellWidth = 2100, indent = 80,
            automatic = true, narrowPage = true).widthPolicy)
        assertEquals(PdfTableWidthPolicy.AUTO_FIT, read("4680", "dxa", indent = 80, automatic = true).widthPolicy)
    }

    @Test
    fun `legacy full-width fixed tables preserve corroborated percentage columns`() {
        val table = read("5000", compatibility = "14", narrowPage = true, percentCells = true)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(listOf(120f, 114f), table.columnWidths)
        assertEquals(14f, table.rightOverflow, .01f)
        val padded = read("5000", compatibility = "14", narrowPage = true,
            percentCells = true, indent = 0, cellEdgePadding = 140)
        assertEquals(-7f, padded.leftIndent, .01f)
        assertEquals(234f, padded.columnWidths.sum(), .01f)
        assertEquals(7f, padded.rightOverflow, .01f)
        for (invalid in listOf(
            { read("5000", cellWidth = 2100, compatibility = "14", narrowPage = true, percentCells = true) },
            { read("5000", compatibility = "14", indent = 80, narrowPage = true, percentCells = true) },
            { read("5000", compatibility = "14", percentCells = true) },
        )) assertThrows(NativeDocxReadException::class.java) { invalid() }
    }

    @Test
    fun `legacy fixed percentage spans retain solid cell outlines and different horizontal widths`() {
        val table = read("5000", compatibility = "14", narrowPage = true,
            percentCells = true, mixedBorders = true)
        val spanning = table.rows.first().cells.single()
        val following = table.rows[1].cells.first()
        assertEquals(1, table.repeatedHeaderRows)
        assertEquals(2, spanning.columnSpan)
        assertEquals(3f, spanning.borders?.top?.border?.width)
        assertEquals(1f, following.borders?.top?.border?.width)
        assertEquals(PdfColor(255, 255, 255), following.borders?.right?.border?.color)
    }

    @Test
    fun `legacy automatic percentage grids retain complete mixed horizontal rules`() {
        val table = read("5000", compatibility = "14", narrowPage = true,
            percentCells = true, mixedBorders = true, automatic = true)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(-4f, table.leftIndent, .01f)
        assertEquals(228f, table.columnWidths.sum(), .01f)
        assertEquals(4f, table.rightOverflow, .01f)
        assertEquals(1, table.repeatedHeaderRows)
        assertEquals(2, table.rows.first().cells.single().columnSpan)
        assertEquals(3f, table.rows.first().cells.single().borders?.top?.border?.width)
        assertEquals(1f, table.rows[1].cells.first().borders?.top?.border?.width)
        assertThrows(NativeDocxReadException::class.java) {
            read("5000", compatibility = "14", narrowPage = true,
                percentCells = true, mixedBorders = true, automatic = true, cellWidth = 2100)
        }
    }

    @Test
    fun `a wide legacy fixed grid can corroborate an overwide percentage`() {
        val table = read("5030", compatibility = "14", narrowPage = true,
            percentCells = true, mixedBorders = true, indent = 0, cellEdgePadding = 126, wideGrid = true)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(18, table.columnWidths.size)
        assertEquals(233.92f, table.columnWidths.sum(), .01f)
        assertEquals(18, table.rows.first().cells.single().columnSpan)
        assertEquals(-6.3f, table.leftIndent, .01f)
        assertThrows(NativeDocxReadException::class.java) {
            read("5030", compatibility = "14", narrowPage = true,
                percentCells = true, indent = 0, cellEdgePadding = 100, wideGrid = true)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("5030", compatibility = "14", narrowPage = true, automatic = true, percentCells = true, wideGrid = true)
        }
    }

    @Test
    fun `complete direct cell borders take precedence over a table outset outline`() {
        val sides = listOf("top", "left", "bottom", "right")
        val outer = sides.joinToString("", "<w:tblBorders>", "</w:tblBorders>") {
            """<w:$it w:val="outset" w:sz="6" w:color="auto" w:space="0"/>"""
        }
        val direct = sides.joinToString("", "<w:tcBorders>", "</w:tcBorders>") {
            """<w:$it w:val="single" w:sz="6" w:color="2C2C2C" w:space="0"/>"""
        }
        val table = read("4680", "dxa", automatic = true) {
            it.replace("<w:tblPr>", "<w:tblPr>$outer").replace("</w:tcPr>", "$direct</w:tcPr>")
        }
        val control = read("4680", "dxa", automatic = true) { it.replace("</w:tcPr>", "$direct</w:tcPr>") }
        assertEquals(control.columnWidths, table.columnWidths)
        assertEquals(control.border, table.border)
        assertEquals(control.rows.first().cells.first().borders, table.rows.first().cells.first().borders)
        assertEquals(PdfColor(44, 44, 44), table.rows.first().cells.first().borders?.left?.border?.color)
    }

    @Test
    fun `a floating grid keeps colored borders and minimum heights with consistent cell preferences`() {
        val anchor = """<w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="text"
            w:horzAnchor="margin" w:tblpY="82"/>"""
        val direct = """<w:tcBorders><w:top w:val="single" w:sz="4" w:color="1D4F2B"/>
            <w:left w:val="single" w:sz="4" w:color="A6A6A5"/>
            <w:bottom w:val="nil"/><w:right w:val="single" w:sz="4" w:color="FFFFFF"/></w:tcBorders>"""
        val minimum = """<w:trPr><w:trHeight w:val="504" w:hRule="atLeast"/></w:trPr>"""
        fun floatingTable(delta: Int): PdfTable = read("4680", "dxa", automatic = true, narrowPage = true) {
            it.replace("<w:tblPr>", "<w:tblPr>$anchor").replace("</w:tcPr>", "$direct</w:tcPr>")
                .replace("<w:tr>", "<w:tr>$minimum")
                .replace("<w:tcW w:w=\"2400\"", "<w:tcW w:w=\"${2400 - delta}\"")
                .replace("<w:tcW w:w=\"2280\"", "<w:tcW w:w=\"${2280 + delta}\"")
        }

        val exact = floatingTable(0)
        val alternatePreferences = floatingTable(51)
        for (table in listOf(exact, alternatePreferences)) {
            assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
            assertEquals(exact.columnWidths, table.columnWidths)
            assertEquals(14f, table.rightOverflow, .01f)
            assertEquals(25.7f, requireNotNull(table.rows.first().minimumHeight), .01f)
            assertEquals(PdfColor(29, 79, 43), table.rows.first().cells.first().borders?.top?.border?.color)
        }
        assertThrows(NativeDocxReadException::class.java) { floatingTable(61) }
    }

    @Test
    fun `fixed percentage rows can omit one corroborated trailing spacer`() {
        val table = read("5000", compatibility = "14", narrowPage = true,
            percentCells = true, mixedBorders = true, trailingPercentage = 37)
        assertEquals(listOf(120f, 112.25f, 1.75f), table.columnWidths)
        assertEquals(1, table.rows.last().omittedTrailingColumns)
        assertEquals(2, table.rows.last().cells.size)

        assertThrows(NativeDocxReadException::class.java) {
            read("5000", compatibility = "14", narrowPage = true, percentCells = true, trailingPercentage = 38)
        }
    }

    private fun read(width: String, kind: String = "pct", cellWidth: Int = 2280, compatibility: String = "15",
        indent: Int? = null, automatic: Boolean = false, narrowPage: Boolean = false,
        percentCells: Boolean = false, mixedBorders: Boolean = false, cellEdgePadding: Int? = null,
        wideGrid: Boolean = false, trailingPercentage: Int? = null, editTable: (String) -> String = { it }): PdfTable {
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

        fun cell(value: Int, span: Int = 1): String {
            val units = if (percentCells) (5000f * value / 4680f).roundToInt() else value
            val type = if (percentCells) "pct" else "dxa"
            val spanElement = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
            val frame = if (!mixedBorders) "" else listOf("top", "bottom", "left", "right").joinToString(
                separator = "", prefix = "<w:tcBorders>", postfix = "</w:tcBorders>") { side ->
                val size = if (side == "top" && span > 1) 24 else 8
                """<w:$side w:val="single" w:sz="$size" w:color="FFFFFF"/>"""
            }
            val padding = cellEdgePadding?.let {
                """<w:tcMar><w:left w:w="$it" w:type="dxa"/><w:right w:w="$it" w:type="dxa"/></w:tcMar>"""
            }.orEmpty()
            return """<w:tc><w:tcPr><w:tcW w:w="$units" w:type="$type"/>$spanElement$frame$padding</w:tcPr>
                <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        }
        val indentation = indent?.let { """<w:tblInd w:w="$it" w:type="dxa"/>""" }.orEmpty()
        val layout = if (automatic) "" else """<w:tblLayout w:type="fixed"/>"""
        val columns = when {
            wideGrid -> List(18) { 260 }
            trailingPercentage != null -> listOf(2400, 2245, 35)
            else -> listOf(2400, 2280)
        }
        val grid = columns.joinToString("") { """<w:gridCol w:w="$it"/>""" }
        val spanning = if (mixedBorders)
            "<w:tr><w:trPr><w:tblHeader/></w:trPr>${cell(4680, columns.size)}</w:tr>" else ""
        val firstRow = if (trailingPercentage == null) columns.joinToString("") { cell(it) }
            else cell(columns.first()) + cell(columns.drop(1).sum(), span = 2)
        val secondRow = when {
            wideGrid -> firstRow
            trailingPercentage != null -> """<w:trPr><w:gridAfter w:val="1"/>
                <w:wAfter w:w="$trailingPercentage" w:type="pct"/></w:trPr>""" +
                columns.dropLast(1).joinToString("") { cell(it) }
            else -> cell(2400) + cell(cellWidth)
        }
        val body = """<w:tbl><w:tblPr><w:tblW w:w="$width" w:type="$kind"/>$indentation$layout
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid>$grid</w:tblGrid>
            $spanning<w:tr>$firstRow</w:tr><w:tr>$secondRow</w:tr></w:tbl>"""
        var section = "<w:sectPr" + original.substringAfter("<w:sectPr")
        if (narrowPage) section = section.replace("w:left=\"1440\"", "w:left=\"3920\"")
            .replace("w:right=\"1440\"", "w:right=\"3920\"")
        parts[part] = (original.substringBefore("<w:body>") + "<w:body>" + editTable(body) + section).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }
}
