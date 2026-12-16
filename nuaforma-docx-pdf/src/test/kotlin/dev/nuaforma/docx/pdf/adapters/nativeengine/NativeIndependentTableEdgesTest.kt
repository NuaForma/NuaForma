package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfEngine
import dev.nuaforma.pdf.PdfFont
import dev.nuaforma.pdf.PdfLineStyle
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableAlignment
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeIndependentTableEdgesTest {
    private fun readTable(table: String, mode: Int, tableStyle: String = ""): PdfTable =
        readDocument(table, mode, tableStyle).blocks.single() as PdfTable

    private fun readDocument(table: String, mode: Int, tableStyle: String = "") = run {
        val parts = PdfFixture.parts()
        if (tableStyle.isNotEmpty()) {
            val styles = "word/styles.xml"
            parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$tableStyle</w:styles>").toByteArray()
        }
        val settings = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/>
            </w:compat></w:settings>"""
        parts["word/settings.xml"] = settings.toByteArray()
        val types = "[Content_Types].xml"
        val type = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$type</Types>").toByteArray()
        val relationships = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$link</Relationships>").toByteArray()
        val path = "word/document.xml"
        val paragraph = "<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r></w:p>"
        parts[path] = parts.getValue(path).decodeToString().replace(paragraph, table).toByteArray()
        NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
    }

    private fun read(width: Int? = null, mode: Int = 15, horizontalRules: Boolean = false): PdfTable {
        val tcW = width?.let { """<w:tcW w:type="dxa" w:w="$it"/>""" }.orEmpty()
        val cell = "<w:tc><w:tcPr>$tcW</w:tcPr><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"
        val row = "<w:tr>$cell$cell</w:tr>"
        val coloredEdges = """<w:tblBorders><w:top w:val="single" w:sz="8" w:color="225588"/>
            <w:left w:val="single" w:sz="16" w:color="882255"/><w:bottom w:val="single" w:sz="10" w:color="449922"/>
            <w:right w:val="single" w:sz="6" w:color="BB2299"/><w:insideH w:val="single" w:sz="4" w:color="0066DD"/>
            <w:insideV w:val="single" w:sz="2" w:color="DD6600"/></w:tblBorders>"""
        val savedRules = """<w:jc w:val="center"/><w:tblBorders><w:top w:val="single" w:sz="4" w:color="2288AA"/>
            <w:left w:val="nil"/><w:bottom w:val="single" w:sz="4" w:color="2288AA"/><w:right w:val="nil"/>
            <w:insideH w:val="single" w:sz="4" w:color="2288AA"/><w:insideV w:val="nil"/></w:tblBorders>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>"""
        val total = if (horizontalRules) 4001 else 4000
        val borders = if (horizontalRules) savedRules else coloredEdges
        val table = """<w:tbl><w:tblPr><w:tblW w:w="$total" w:type="dxa"/><w:tblLayout w:type="fixed"/>$borders
            </w:tblPr><w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>$row$row</w:tbl>"""
        return readTable(table, mode)
    }

    @Test
    fun `independent colored edges retain their own widths and leave clearance for cell text`() {
        for (width in listOf(null, 2000)) {
            val table = read(width)
            assertEquals(listOf(100f, 100f), table.columnWidths)
            val first = table.rows[0].cells[0]
            val next = table.rows[1].cells[0]
            val edges = requireNotNull(first.borders)
            assertEquals(2f, edges.left?.border?.width)
            assertEquals(PdfColor(136, 34, 85), edges.left?.border?.color)
            assertEquals(.25f, edges.right?.border?.width)
            assertEquals(edges.bottom, next.borders?.top)
            assertEquals(1f, first.margins?.left)
            assertEquals(.5f, first.margins?.right)
        }
    }

    @Test
    fun `fixed mixed edges keep their colors across spans and a saved trailing omission`() {
        val grid = """<w:tblGrid><w:gridCol w:w="800"/><w:gridCol w:w="1200"/><w:gridCol w:w="25"/></w:tblGrid>"""
        val inherited = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            .joinToString("") { name -> """<w:$name w:val="single" w:sz="4" w:color="8DB3E1"/>""" }
        val margins = listOf("top", "left", "bottom", "right").joinToString("") { name ->
            """<w:$name w:type="dxa" w:w="0"/>"""
        }
        fun cell(width: Int, extra: String = "", text: String = "Cell"): String {
            val content = if (text.isEmpty()) "<w:p/>" else "<w:p><w:r><w:t>$text</w:t></w:r></w:p>"
            return """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$extra</w:tcPr>$content</w:tc>"""
        }
        val span = cell(2000, """<w:gridSpan w:val="2"/>""")
        val firstTail = cell(25, """<w:vMerge w:val="restart"/>""", text = "")
        val secondTail = cell(25, "<w:vMerge/>", text = "")
        val mixed = """<w:tcBorders><w:top w:val="single" w:sz="8" w:color="ACB8C9"/></w:tcBorders>"""
        val trailing = """<w:trPr><w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="25"/></w:trPr>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="2025" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblBorders>$inherited</w:tblBorders><w:tblCellMar>$margins</w:tblCellMar></w:tblPr>$grid
            <w:tr>$span$firstTail</w:tr><w:tr>$span$secondTail</w:tr>
            <w:tr>$trailing${cell(800, mixed)}${cell(1200)}</w:tr></w:tbl>"""
        val source = readDocument(table, 15)
        val decoded = source.blocks.single() as PdfTable
        assertEquals(listOf(40f, 60f, 1.25f), decoded.columnWidths)
        assertEquals(2, decoded.rows.first().cells.last().rowSpan)
        assertEquals(1, decoded.rows.last().omittedTrailingColumns)
        assertEquals(PdfColor(141, 179, 225), decoded.rows.first().cells.first().borders?.top?.border?.color)
        val direct = requireNotNull(decoded.rows.last().cells.first().borders?.top?.border)
        assertEquals(1f, direct.width)
        assertEquals(PdfColor(172, 184, 201), direct.color)
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf"))
            .use { PdfFont("regular", it.readBytes()) }
        Loader.loadPDF(PdfEngine().render(source, listOf(font))).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val page = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            val pixels = page.getRGB(142, 142, 210, 115, null, 0, 210)
            for (color in listOf(0x8db3e1, 0xacb8c9)) {
                assertTrue(pixels.count { it and 0xffffff == color } > 15, "Missing table rule color $color")
            }
        }
    }

    @Test
    fun `legacy edges and explicit fixed grid disagreements retain their diagnostics`() {
        val legacy = assertThrows(NativeDocxReadException::class.java) { read(mode = 12) }
        assertEquals("Table edges with independent visibility require a flat modern body table or a single qualified page-band rule", legacy.message)
        val mismatch = assertThrows(NativeDocxReadException::class.java) { read(width = 1900) }
        assertEquals("Inconsistent cell width", mismatch.message)
    }

    @Test
    fun `partial direct borders replace or suppress independent saved table edges`() {
        for (layout in listOf("fixed", "autofit")) {
            val table = readTable(partialDirectBorders(layout), mode = 15)
            val (first, second) = table.rows.single().cells
            assertNull(first.borders?.top)
            assertEquals(PdfColor(0, 0, 0), second.borders?.top?.border?.color)
            assertEquals(.5f, second.borders?.top?.border?.width)
            assertEquals(PdfColor(34, 85, 136), first.borders?.bottom?.border?.color)
            assertEquals(first.borders?.bottom, second.borders?.bottom)
        }
    }

    @Test
    fun `ordinary single edges with a zero or omitted width keep the thinnest visible rule`() {
        val source = partialDirectBorders("fixed")
        val declared = """<w:top w:val="single" w:sz="4""""
        for (size in listOf(""" w:sz="0"""", "")) {
            val table = readTable(source.replace(declared, """<w:top w:val="single"$size"""), 15)
            val (suppressed, visible) = table.rows.single().cells
            assertNull(suppressed.borders?.top)
            assertEquals(.125f, visible.borders?.top?.border?.width)
            assertEquals(PdfColor(0, 0, 0), visible.borders?.top?.border?.color)
        }
        assertThrows(NativeDocxReadException::class.java) {
            readTable(source.replace(declared, """<w:top w:val="inset" w:sz="0""""), 15)
        }
    }

    @Test
    fun `direct dashed cell edges retain the Word stroke and distinct precedence`() {
        val original = partialDirectBorders("fixed")
        val solid = """<w:top w:val="single" w:sz="4"""
        for ((size, expected) in listOf(4 to .48f, 6 to .72f)) {
            val table = readTable(original.replace(solid, """<w:top w:val="dashed" w:sz="$size"""), 15)
            val (first, second) = table.rows.single().cells
            val edge = requireNotNull(second.borders?.top)
            assertEquals(PdfLineStyle.DASHED, edge.lineStyle)
            assertEquals(expected, edge.border.width)
            assertEquals(PdfColor(0, 0, 0), edge.border.color)
            check(edge.priority < requireNotNull(first.borders?.bottom).priority)
        }
        assertThrows(NativeDocxReadException::class.java) {
            readTable(original.replace(solid, """<w:top w:val="dashed" w:sz="8"""), 15)
        }
        assertThrows(NativeDocxReadException::class.java) {
            readTable(original.replace(solid, """<w:top w:val="dashed" w:sz="4" w:space="1"""), 15)
        }
    }

    @Test
    fun `uniform half-point double borders keep a saved grid and simple horizontal spans`() {
        val edges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { side ->
            """<w:$side w:val="double" w:sz="4" w:space="0" w:color="224466"/>"""
        }
        fun cell(width: Int, span: String = "") = """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$span</w:tcPr>
            <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/><w:tblBorders>$edges</w:tblBorders></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
            <w:tr>${cell(2000)}${cell(2000)}</w:tr><w:tr>${cell(4000, """<w:gridSpan w:val="2"/>""")}</w:tr></w:tbl>"""
        val saved = readTable(table, 15)
        assertEquals(PdfTableWidthPolicy.FIXED, saved.widthPolicy)
        assertEquals(2, saved.rows.last().cells.single().columnSpan)
        assertNull(saved.border)
        for (row in saved.rows) for (physical in row.cells) {
            val border = requireNotNull(physical.borders?.top)
            assertEquals(PdfLineStyle.DOUBLE, border.lineStyle)
            assertEquals(1.44f, border.border.width)
            assertEquals(PdfColor(34, 68, 102), border.border.color)
        }
        assertThrows(NativeDocxReadException::class.java) { readTable(table.replaceFirst("224466", "332211"), 15) }
        assertThrows(NativeDocxReadException::class.java) { readTable(table.replaceFirst("w:w=\"2000\"", "w:w=\"1990\""), 15) }
    }


    @Test
    fun `a zero width direct none edge suppresses the inherited edge like nil`() {
        val absent = """<w:top w:val="nil"/>"""
        val none = """<w:top w:val="none" w:sz="0" w:color="FFFFFF"/>"""
        for (layout in listOf("fixed", "autofit")) {
            val source = partialDirectBorders(layout)
            val expected = readTable(source, mode = 15).rows.single().cells.map { it.borders }
            val actual = readTable(source.replace(absent, none), mode = 15).rows.single().cells.map { it.borders }
            assertNull(actual.first()?.top)
            assertEquals(expected, actual)
            assertThrows(NativeDocxReadException::class.java) {
                readTable(source.replace(absent, none.replace("""w:sz="0"""", """w:sz="6"""")), mode = 15)
            }
        }
    }

    @Test
    fun `partial direct borders require a flat complete matching physical grid`() {
        for (table in listOf(
            partialDirectBorders("autofit", firstWidth = 1980),
            partialDirectBorders("fixed", merging = """<w:vMerge w:val="restart"/>"""),
        )) {
            assertThrows(NativeDocxReadException::class.java) { readTable(table, mode = 15) }
        }
    }

    @Test
    fun `merged cells retain their first top edge and final bottom edge`() {
        for (sparse in listOf(false, true)) {
            val source = verticalMerge(sparse)
            val table = readTable(source, mode = 15)
            val origin = table.rows.first().cells.first()
            assertEquals(3, origin.rowSpan)
            assertEquals(.5f, origin.borders?.top?.border?.width)
            assertEquals(origin.borders?.top, origin.borders?.bottom)
            assertEquals(origin.borders, readTable(source.replace("center", "top"), mode = 15).rows.first().cells.first().borders)
        }
        val suppressed = readTable(verticalMerge(sparse = false, lastBottom = absentBorder("bottom")), mode = 15)
        assertNull(suppressed.rows.first().cells.first().borders?.bottom)
    }

    @Test
    fun `merged independent edges retain width and continuation content checks`() {
        for (source in listOf(
            verticalMerge(sparse = true, continuationWidth = 2180),
            verticalMerge(sparse = true, continuationText = "Unexpected content"),
        )) {
            assertThrows(NativeDocxReadException::class.java) { readTable(source, mode = 15) }
        }
    }

    @Test
    fun `automatic physical trailing omissions retain their saved grid when each row agrees`() {
        fun fixture(remainingWidth: Int = 1900, remaining: String = "80", resumeFullRows: Boolean = false): String {
            fun cell(width: Int, span: Int = 1) = """
                <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>${if (span == 1) "" else "<w:gridSpan w:val=\"$span\"/>"}</w:tcPr>
                <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>
            """.trimIndent()
            val filled = "<w:tr>${cell(2000)}${cell(1980, 2)}</w:tr>"
            val omitted = """
                <w:tr><w:trPr><w:gridAfter w:val="1"/><w:wAfter w:w="$remaining" w:type="dxa"/></w:trPr>
                   ${cell(2000)}${cell(remainingWidth)}</w:tr>
            """.trimIndent()
            return """<w:tbl><w:tblPr><w:tblW w:w="3980" w:type="dxa"/></w:tblPr><w:tblGrid>
                <w:gridCol w:w="2000"/><w:gridCol w:w="1900"/><w:gridCol w:w="80"/></w:tblGrid>
                $filled$omitted${if (resumeFullRows) filled else omitted}</w:tbl>"""
        }

        val table = readTable(fixture(), mode = 15)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(listOf(100f, 95f, 4f), table.columnWidths)
        assertEquals(listOf(0, 1, 1), table.rows.map { it.omittedTrailingColumns })
        for (invalid in listOf(fixture(remainingWidth = 1880), fixture(remaining = "85"), fixture(resumeFullRows = true))) {
            assertThrows(NativeDocxReadException::class.java) { readTable(invalid, mode = 15) }
        }
    }

    @Test
    fun `bordered automatic table retains an interior row with no trailing cell`() {
        val edge = simpleBorder("right")
        fun cell(width: Int, border: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$border</w:tcPr>
                <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val left = cell(1700)
        val middle = cell(1800, "<w:tcBorders>$edge</w:tcBorders>")
        val full = "<w:tr>$left$middle${cell(2400)}</w:tr>"
        val partial = """<w:tr><w:trPr><w:gridAfter w:val="1"/><w:wAfter w:w="2400" w:type="dxa"/>
            </w:trPr>$left$middle</w:tr>"""
        val source = """<w:tbl><w:tblPr><w:tblW w:w="5900" w:type="dxa"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/>
            <w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>
            <w:gridCol w:w="1700"/><w:gridCol w:w="1800"/><w:gridCol w:w="2400"/></w:tblGrid>
            $full$partial$full</w:tbl>"""
        val table = readTable(source, mode = 15)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(listOf(85f, 90f, 120f), table.columnWidths)
        assertEquals(listOf(3, 2, 3), table.rows.map { it.cells.size })
        assertEquals(listOf(0, 1, 0), table.rows.map { it.omittedTrailingColumns })
        assertEquals(.5f, table.rows[1].cells[1].borders?.right?.border?.width)
        for (invalid in listOf(
            source.replace("$full$partial$full", "$full$partial$partial$full"),
            source.replace("$full$partial$full", "$partial$full$full"),
            source.replace("""w:wAfter w:w="2400"""", """w:wAfter w:w="2399""""),
            source.replace("""w:tcW w:w="1800"""", """w:tcW w:w="1799""""),
            source.replace("""w:tblW w:w="5900"""", """w:tblW w:w="5899""""),
        )) {
            assertThrows(NativeDocxReadException::class.java) { readTable(invalid, mode = 15) }
        }
    }

    @Test
    fun `centered automatic grids retain a full heading and preserve independently painted cell rules`() {
        val inset = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="108" w:type="dxa"/>""" }
        val outline = listOf("top", "left", "bottom", "right", "insideV").joinToString("", transform = ::simpleBorder)
        val top = simpleBorder("top").replace("sz=\"4\"", "sz=\"6\"")
        fun cell(width: Int, extra: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$extra</w:tcPr>
                <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val heading = cell(3900, """<w:gridSpan w:val="2"/><w:tcBorders>$top</w:tcBorders>""")
        val body = cell(2000, "<w:tcBorders>$top</w:tcBorders>") + cell(1900)
        val fixture = """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:jc w:val="center"/>
            <w:tblBorders>$outline${absentBorder("insideH")}</w:tblBorders><w:tblCellMar>$inset</w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="1900"/></w:tblGrid><w:tr>$heading</w:tr>
            <w:tr>$body</w:tr><w:tr>$body</w:tr></w:tbl>"""
        val table = readTable(fixture, mode = 15)
        assertEquals(PdfTableAlignment.CENTER, table.alignment)
        assertEquals(PdfTableWidthPolicy.AUTO_FIT, table.widthPolicy)
        assertEquals(195f, table.preferredWidth?.points)
        assertEquals(2, table.rows.first().cells.single().columnSpan)
        assertEquals(.75f, table.rows.first().cells.single().borders?.top?.border?.width)
        assertEquals(.5f, table.rows[1].cells[0].borders?.right?.border?.width)
        assertThrows(NativeDocxReadException::class.java) {
            readTable(fixture.replace("""w:tcW w:w="1900"""", """w:tcW w:w="1902""""), mode = 15)
        }
    }

    @Test
    fun `centered merged heading may use coherent physical preferences above a stale saved grid`() {
        val margin = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="108" w:type="dxa"/>""" }
        val outline = listOf("top", "left", "bottom", "right", "insideH").joinToString("", transform = ::simpleBorder)
        val inherited = """<w:style w:type="table" w:styleId="Outline"><w:tblPr>
            <w:tblBorders>$outline</w:tblBorders><w:tblCellMar>$margin</w:tblCellMar></w:tblPr></w:style>"""
        val top = simpleBorder("top").replace("""sz="4"""", """sz="6"""")
        fun cell(width: Int, shape: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$shape<w:tcBorders>$top</w:tcBorders></w:tcPr>
                <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val heading = cell(3900, """<w:gridSpan w:val="2"/>""")
        val detail = cell(2000) + cell(1900)
        val fixture = """<w:tbl><w:tblPr><w:tblStyle w:val="Outline"/><w:tblW w:w="0" w:type="auto"/><w:jc w:val="center"/>
            <w:tblBorders>${absentBorder("insideH")}</w:tblBorders></w:tblPr>
            <w:tblGrid><w:gridCol w:w="1900"/><w:gridCol w:w="1800"/></w:tblGrid>
            <w:tr>$heading</w:tr><w:tr>$detail</w:tr><w:tr>$detail</w:tr></w:tbl>"""
        val table = readTable(fixture, mode = 15, tableStyle = inherited)
        assertEquals(PdfTableAlignment.CENTER, table.alignment)
        assertEquals(listOf(100f, 95f), table.columnWidths)
        assertEquals(.75f, table.rows.first().cells.single().borders?.top?.border?.width)
        val fittedSource = fixture.replace(heading, cell(9800, """<w:gridSpan w:val="2"/>"""))
            .replace(detail, cell(4000) + cell(5800))
            .replace("""<w:gridCol w:w="1900"/><w:gridCol w:w="1800"/>""",
                """<w:gridCol w:w="3620"/><w:gridCol w:w="5730"/>""")
        val fitted = readTable(fittedSource, mode = 15, tableStyle = inherited)
        assertEquals(listOf(181f, 286.5f), fitted.columnWidths)
        assertEquals(467.5f, fitted.preferredWidth?.points)
        assertEquals(listOf(181f, 286.5f), fitted.rows[1].cells.map { it.preferredWidth?.points })
        assertThrows(NativeDocxReadException::class.java) {
            readTable(fixture.replaceFirst(detail, cell(2000) + cell(1898)), mode = 15, tableStyle = inherited)
        }
    }

    @Test
    fun `centered spans retain their complete cell strokes over a partial table outline`() {
        val margins = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="170" w:type="dxa"/>""" }
        val outline = listOf("top", "left", "bottom", "insideH").joinToString("", transform = ::simpleBorder)
        val edges = listOf("top", "left", "bottom", "right").joinToString("", transform = ::simpleBorder)
        fun cell(width: Int, span: Int) = """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>
            ${if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""}<w:tcBorders>$edges</w:tcBorders></w:tcPr>
            <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc>"""
        val firstPair = cell(1600, 1) + cell(2400, 2)
        val fixture = """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:jc w:val="center"/>
            <w:tblBorders>$outline</w:tblBorders><w:tblCellMar>$margins</w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="400"/><w:gridCol w:w="2000"/></w:tblGrid>
            <w:tr>${cell(4000, 3)}</w:tr><w:tr>$firstPair</w:tr>
            <w:tr>${cell(2000, 2)}${cell(2000, 1)}</w:tr></w:tbl>"""
        val table = readTable(fixture, mode = 15)
        assertEquals(PdfTableAlignment.CENTER, table.alignment)
        assertEquals(listOf(80f, 20f, 100f), table.columnWidths)
        assertEquals(listOf(listOf(3), listOf(1, 2), listOf(2, 1)), table.rows.map { row -> row.cells.map { it.columnSpan } })
        assertTrue(table.rows.flatMap { it.cells }.all { cell -> cell.borders?.let {
            listOf(it.top, it.left, it.bottom, it.right).all { edge -> edge?.border?.width == .5f }
        } == true })
        for (invalid in listOf(
            fixture.replaceFirst(firstPair, firstPair.replaceFirst(simpleBorder("right"), "")),
            fixture.replaceFirst(firstPair, firstPair.replaceFirst("000000", "0000FF")),
            fixture.replaceFirst("""w:tcW w:w="2400"""", """w:tcW w:w="2399""""),
        )) assertThrows(NativeDocxReadException::class.java) { readTable(invalid, mode = 15) }
    }

    @Test
    fun `a fixed single column accepts repeated matching outer edges without inner rules`() {
        val margins = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="108" w:type="dxa"/>""" }
        val outline = listOf("top", "left", "bottom", "right").joinToString("", transform = ::simpleBorder)
        val sides = simpleBorder("left") + simpleBorder("right")
        val top = simpleBorder("top")
        fun row(edges: String) = """<w:tr><w:tc><w:tcPr><w:tcBorders>$edges</w:tcBorders></w:tcPr>
            <w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc></w:tr>"""
        val source = """<w:tbl><w:tblPr><w:tblW w:w="3900" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblBorders>$outline${absentBorder("insideH")}${absentBorder("insideV")}</w:tblBorders>
            <w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="3900"/></w:tblGrid>
            ${row(top + sides)}${row(sides)}${row(sides)}</w:tbl>"""
        val table = readTable(source, mode = 15)
        assertEquals(listOf(195f), table.columnWidths)
        assertEquals(.5f, table.rows.first().cells.single().borders?.top?.border?.width)
        assertNull(table.rows[1].cells.single().borders?.top)
        assertNull(table.rows[1].cells.single().borders?.bottom)
        assertEquals(.5f, table.rows.last().cells.single().borders?.bottom?.border?.width)
        for (invalid in listOf(
            source.replace(row(sides), row(top + sides)),
            source.replace(row(sides), row(sides.replace("000000", "0000FF"))),
        )) assertThrows(NativeDocxReadException::class.java) { readTable(invalid, mode = 15) }
    }

    @Test
    fun `legacy borderless automatic columns retain intermittent trailing omissions`() {
        fun cell(width: Int, span: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$span</w:tcPr>
            <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val full = "<w:tr>${cell(2300)}${cell(2608, """<w:gridSpan w:val="2"/>""")}</w:tr>"
        val partial = """<w:tr><w:trPr><w:gridAfter w:val="1"/><w:wAfter w:w="108" w:type="dxa"/>
            </w:trPr>${cell(2300)}${cell(2500)}</w:tr>"""
        val source = """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/>
            <w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2300"/><w:gridCol w:w="2500"/><w:gridCol w:w="108"/></w:tblGrid>
            $full$partial$full$partial</w:tbl>"""
        for (mode in listOf(11, 12)) {
            val table = readTable(source, mode)
            assertEquals(PdfTableWidthPolicy.AUTO_FIT, table.widthPolicy)
            assertEquals(listOf(115f, 125f, 5.4f), table.columnWidths)
            assertEquals(listOf(0, 1, 0, 1), table.rows.map { it.omittedTrailingColumns })
            assertEquals(listOf(2, 1, 2, 1), table.rows.map { it.cells.last().columnSpan })
        }
        for (invalid in listOf(source.replace("$full$partial", partial),
            source.replace("""w:tcW w:w="2500"""", """w:tcW w:w="2400""""),
            source.replace("""w:wAfter w:w="108"""", """w:wAfter w:w="106""""))) {
            assertThrows(NativeDocxReadException::class.java) { readTable(invalid, 11) }
        }
        assertThrows(NativeDocxReadException::class.java) { readTable(source, 15) }
    }

    @Test
    fun `automatic grids retain a narrow leading omission when all following cells span the exact grid`() {
        fun fixture(omitted: Int = 10, firstWidth: Int = 3990, followingWidth: Int = 4000, resumedOmission: Boolean = false): String {
            val margin = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="90" w:type="dxa"/>""" }
            fun row(width: Int, isOmitted: Boolean) = "<w:tr>" +
                (if (isOmitted) """<w:trPr><w:gridBefore w:val="1"/><w:wBefore w:w="$omitted" w:type="dxa"/></w:trPr>""" else "") +
                """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>""" +
                (if (isOmitted) "" else """<w:gridSpan w:val="2"/>""") +
                "<w:tcBorders>" + simpleBorder("top") + "</w:tcBorders></w:tcPr>" +
                "<w:p><w:r><w:t>Text</w:t></w:r></w:p></w:tc></w:tr>"
            val first = row(firstWidth, true)
            val following = row(followingWidth, false)
            return """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/>
                <w:tblCellMar>$margin</w:tblCellMar></w:tblPr><w:tblGrid>
                <w:gridCol w:w="10"/><w:gridCol w:w="3990"/></w:tblGrid>
                $first$following${if (resumedOmission) first else following}</w:tbl>"""
        }

        val table = readTable(fixture(), 15)
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(listOf(.5f, 199.5f), table.columnWidths)
        assertEquals(listOf(1, 0, 0), table.rows.map { it.omittedLeadingColumns })
        assertEquals(listOf(1, 2, 2), table.rows.map { it.cells.single().columnSpan })
        assertEquals(.5f, table.rows.first().cells.single().borders?.top?.border?.width)
        val dashed = readTable(fixture().replace("""w:val="single""", """w:val="dashed"""), 15)
        assertEquals(PdfLineStyle.DASHED, dashed.rows.first().cells.single().borders?.top?.lineStyle)
        assertEquals(.48f, dashed.rows.first().cells.single().borders?.top?.border?.width)
        for (negative in listOf(fixture(omitted = 20), fixture(firstWidth = 3970),
            fixture(followingWidth = 3980), fixture(resumedOmission = true))) {
            assertThrows(NativeDocxReadException::class.java) { readTable(negative, 15) }
        }
    }

    private fun verticalMerge(sparse: Boolean, lastBottom: String = simpleBorder("bottom"),
                              continuationWidth: Int = 2200, continuationText: String = ""): String {
        val outline = listOf("top", "bottom", "left", "right", "insideV") + if (sparse) emptyList() else listOf("insideH")
        val margins = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:w="90" w:type="dxa"/>""" }
        val rows = (0..2).joinToString("") { row ->
            val merge = if (row == 0) """<w:vMerge w:val="restart"/>""" else "<w:vMerge/>"
            val align = if (sparse && row > 0) "center" else "top"
            val width = if (row == 1) continuationWidth else 2200
            val edges = if (!sparse && row > 0) "<w:tcBorders>" + absentBorder("top") +
                (if (row == 1) absentBorder("bottom") else lastBottom) + "</w:tcBorders>" else ""
            val adjacentEdges = if (sparse) "<w:tcBorders>" + simpleBorder("top") + simpleBorder("bottom") + "</w:tcBorders>" else ""
            val content = if (row == 0) "Origin" else if (row == 1) continuationText else ""
            """<w:tr><w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$merge$edges<w:vAlign w:val="$align"/></w:tcPr>
            <w:p><w:r><w:t>$content</w:t></w:r></w:p></w:tc>
            <w:tc><w:tcPr><w:tcW w:w="3400" w:type="dxa"/>$adjacentEdges</w:tcPr>
            <w:p><w:r><w:t>Adjacent row</w:t></w:r></w:p></w:tc></w:tr>"""
        }
        return """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders>${outline.joinToString("", transform = ::simpleBorder)}</w:tblBorders>
            <w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="2200"/><w:gridCol w:w="3400"/></w:tblGrid>$rows</w:tbl>"""
    }

    private fun absentBorder(side: String) = """<w:$side w:val="nil"/>"""

    @Test
    fun `fixed legacy tables accept an explicitly hidden interior merge edge in a uniform grid`() {
        fun table(top: String, tableBorders: String): String {
            val first = """<w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/></w:tcPr><w:p/></w:tc>"""
            val origin = """<w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/><w:vMerge w:val="restart"/></w:tcPr>
                <w:p><w:r><w:t>Origin</w:t></w:r></w:p></w:tc>"""
            val continuation = """<w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/><w:vMerge/>
                <w:tcBorders>$top</w:tcBorders></w:tcPr><w:p/></w:tc>"""
            return """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblLayout w:type="fixed"/>$tableBorders
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                    <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
                <w:tr>$first$origin</w:tr><w:tr>$first$continuation</w:tr></w:tbl>"""
        }

        val sides = listOf("top", "left", "bottom", "right", "insideH", "insideV")
        val uniform = "<w:tblBorders>${sides.joinToString("", transform = ::simpleBorder)}</w:tblBorders>"
        for (grid in listOf("", uniform)) {
            val document = readTable(table(absentBorder("top"), grid), 14)
            val merged = document.rows.first().cells.last()
            assertEquals(2, merged.rowSpan)
            assertNull(merged.borders)
            assertEquals(if (grid.isEmpty()) null else .5f, document.border?.width)
        }
        assertThrows(NativeDocxReadException::class.java) { readTable(table(simpleBorder("top"), ""), 14) }
    }

    @Test
    fun `fixed legacy grids retain fine direct cell borders of a different color`() {
        fun table(size: Int): String {
            val sides = listOf("top", "left", "bottom", "right")
            val outline = (sides + listOf("insideH", "insideV")).joinToString("") { side ->
                """<w:$side w:val="single" w:sz="4" w:color="1A1A18"/>"""
            }
            val fineEdges = sides.joinToString("") { side -> """<w:$side w:val="single" w:sz="$size" w:color="000000"/>""" }
            fun cells(edges: String) = """
                <w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/>$edges</w:tcPr><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>
            """.repeat(2)
            return """<w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblLayout w:type="fixed"/>
                <w:tblBorders>$outline</w:tblBorders>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>
                    <w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
                <w:tr>${cells("")}</w:tr><w:tr>${cells("<w:tcBorders>$fineEdges</w:tcBorders>")}</w:tr></w:tbl>"""
        }

        val result = readTable(table(2), 14)
        val thick = requireNotNull(result.rows.first().cells.first().borders?.left?.border)
        val thin = requireNotNull(result.rows.last().cells.first().borders?.left?.border)
        assertEquals(.5f, thick.width)
        assertEquals(PdfColor(26, 26, 24), thick.color)
        assertEquals(.25f, thin.width)
        assertEquals(PdfColor(0, 0, 0), thin.color)
        assertThrows(NativeDocxReadException::class.java) { readTable(table(3), 14) }
    }

    private fun simpleBorder(side: String) = """<w:$side w:val="single" w:sz="4" w:color="000000"/>"""
    private fun partialDirectBorders(layout: String, firstWidth: Int = 2000, merging: String = ""): String = """
        <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/><w:tblLayout w:type="$layout"/>
        <w:tblBorders><w:top w:val="single" w:sz="16" w:color="993333"/>
        <w:bottom w:val="single" w:sz="8" w:color="225588"/></w:tblBorders></w:tblPr>
        <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid><w:tr>
        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$firstWidth"/>$merging<w:tcBorders>
        <w:top w:val="nil"/></w:tcBorders></w:tcPr><w:p><w:r><w:t>First</w:t></w:r></w:p></w:tc>
        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2000"/><w:tcBorders><w:top w:val="single" w:sz="4"
        w:color="000000"/></w:tcBorders></w:tcPr><w:p><w:r><w:t>Second</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
    """.trimIndent()

    @Test
    fun `a complete rounded legacy grid retains its centered horizontal rules`() {
        val table = read(width = 2001, mode = 14, horizontalRules = true)
        assertEquals(listOf(100f, 100f), table.columnWidths)
        assertEquals(PdfTableAlignment.CENTER, table.alignment)
        val first = requireNotNull(table.rows[0].cells[0].borders)
        val next = requireNotNull(table.rows[1].cells[0].borders)
        assertEquals(PdfColor(34, 136, 170), first.top?.border?.color)
        assertEquals(first.bottom, next.top)
        assertEquals(first.top, next.bottom)
        assertNull(first.left)
        assertNull(first.right)
        val failure = assertThrows(NativeDocxReadException::class.java) {
            read(width = 2002, mode = 14, horizontalRules = true)
        }
        assertEquals("Table width differs from grid", failure.message)
    }

    @Test
    fun `a fixed Word 2010 table retains its distinct outlines across saved horizontal spans`() {
        val borders = (listOf("top", "left", "bottom", "right") + listOf("insideH", "insideV"))
            .joinToString("") { side ->
                val color = if (side.startsWith("inside")) "BFBFBF" else "000000"
                """<w:$side w:val="single" w:sz="4" w:color="$color"/>"""
            }
        fun cell(width: Int, span: String = "") = """
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$span</w:tcPr><w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val indent = """<w:tblInd w:type="dxa" w:w="108"/>"""
        val table = """
            <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/>$indent<w:tblBorders>$borders</w:tblBorders>
                <w:tblLayout w:type="fixed"/></w:tblPr>
              <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1200"/></w:tblGrid>
              <w:tr>${cell(1800)}${cell(1200)}</w:tr>
              <w:tr>${cell(3000, """<w:gridSpan w:val="2"/>""")}</w:tr>
            </w:tbl>
        """.trimIndent()
        val model = readTable(table, 14)
        assertEquals(5.4f, model.cellMargins.left)
        assertEquals(0f, model.leftIndent)
        assertEquals(PdfColor(191, 191, 191), model.rows.first().cells.first().borders?.right?.border?.color)
        assertEquals(PdfColor(0, 0, 0), model.rows.last().cells.single().borders?.right?.border?.color)
        assertThrows(NativeDocxReadException::class.java) { readTable(table.replace(indent, ""), 14) }
    }
}
