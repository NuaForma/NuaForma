package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeThemedTableBorderTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `solid theme-colored table and cell borders use the embedded palette`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source))
        val document = parts.getValue(part).decodeToString()
        val accent = Regex("""<a:accent1>\s*<a:srgbClr val="([0-9A-Fa-f]{6})"""")

        fun color(base: Boolean): String {
            val rgb = requireNotNull(accent.find(parts.getValue(theme).decodeToString())).groupValues[1]
            return if (base) """w:color="$rgb"""" else """w:color="DE2222" w:themeColor="accent1""""
        }

        fun image(table: Boolean, attrs: String) = Loader.loadPDF(support.generate(
            PdfFixture.zip(parts + (part to fixture(document, table, attrs).toByteArray())), "standard",
        )).use { PDFRenderer(it).renderImageWithDPI(0, 96f) }

        val borders = listOf(color(true) to color(false),
            """w:color="547FB4"""" to """w:color="DE2222" w:themeColor="text1" w:themeTint="99"""",
            """w:color="84A8CF"""" to """w:color="DE2222" w:themeColor="background1" w:themeShade="BF"""")
        for (table in listOf(true, false)) for ((explicit, themed) in borders) {
            assertImagesMatch(image(table, explicit), image(table, themed)) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
    }

    @Test
    fun `explicit row rules cover a table style's internal horizontal border`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", """
            <w:style w:type="table" w:styleId="DemoRules"><w:name w:val="Demo Rules"/>
              <w:tblPr><w:tblBorders><w:insideH w:val="single" w:sz="4" w:color="CCCCCC"/></w:tblBorders></w:tblPr>
            </w:style></w:styles>
        """.trimIndent()).toByteArray()
        fun cell(top: Int, text: String) = """
            <w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/><w:tcBorders>
              <w:top w:val="single" w:sz="$top" w:color="222222"/>
              <w:bottom w:val="single" w:sz="4" w:color="222222"/>
            </w:tcBorders></w:tcPr><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val document = """
            <w:document xmlns:w="${PdfFixture.W}"><w:body><w:tbl><w:tblPr>
              <w:tblStyle w:val="DemoRules"/><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
              <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
            </w:tblPr><w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
              <w:tr>${cell(8, "Heading one")}${cell(8, "Heading two")}</w:tr>
              <w:tr>${cell(4, "Left")}${cell(4, "Right")}</w:tr>
            </w:tbl><w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440"
              w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>
        """.trimIndent()
        parts[part] = document.toByteArray()
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            .blocks.filterIsInstance<PdfTable>().single()
        assertNull(table.border)
        for ((index, row) in table.rows.withIndex()) for (cell in row.cells) {
            val borders = requireNotNull(cell.borders)
            assertEquals(PdfColor(34, 34, 34), borders.top?.border?.color)
            assertEquals(if (index == 0) 1f else .5f, borders.top?.border?.width)
            assertEquals(.5f, borders.bottom?.border?.width)
            assertNull(borders.left)
            assertNull(borders.right)
        }
    }

    @Test
    fun `a full-width percentage style keeps horizontal outer rules and merged cell rules`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", """
            <w:style w:type="table" w:styleId="HorizontalRules"><w:name w:val="Horizontal Rules"/>
              <w:tblPr><w:tblBorders><w:top w:val="single" w:sz="8" w:color="31B6FD"/>
                <w:bottom w:val="single" w:sz="8" w:color="31B6FD"/></w:tblBorders></w:tblPr>
            </w:style></w:styles>
        """.trimIndent()).toByteArray()
        fun cell(width: Int, label: String, extra: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="pct"/>$extra</w:tcPr>
              <w:p><w:r><w:t>$label</w:t></w:r></w:p></w:tc>
        """.trimIndent()
        val span = """<w:gridSpan w:val="2"/><w:tcBorders><w:top w:val="single" w:sz="4" w:color="000000"/></w:tcBorders>"""
        parts[part] = """
            <w:document xmlns:w="${PdfFixture.W}"><w:body><w:tbl><w:tblPr>
              <w:tblStyle w:val="HorizontalRules"/><w:tblW w:w="5000" w:type="pct"/>
            </w:tblPr><w:tblGrid><w:gridCol w:w="4680"/><w:gridCol w:w="4680"/></w:tblGrid>
              <w:tr>${cell(2500, "Left")}${cell(2500, "Right")}</w:tr>
              <w:tr>${cell(5000, "Merged", span)}</w:tr>
            </w:tbl><w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440"
              w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>
        """.trimIndent().toByteArray()

        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            .blocks.filterIsInstance<PdfTable>().single()

        assertEquals(listOf(234f, 234f), table.columnWidths)
        val merged = table.rows.last().cells.single()
        assertEquals(2, merged.columnSpan)
        assertEquals(PdfColor(0, 0, 0), merged.borders?.top?.border?.color)
        assertEquals(PdfColor(49, 182, 253), merged.borders?.bottom?.border?.color)
        assertNull(merged.borders?.left)
        assertNull(merged.borders?.right)
    }

    @Test
    fun `a saved automatic grid combines horizontal and vertical spans with a thicker outline`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()

        fun stroke(side: String, size: Int) = """<w:$side w:val="single" w:sz="$size" w:space="0" w:color="auto"/>"""

        fun cell(width: Int, text: String, extra: String = "") = """
            <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$extra</w:tcPr><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:tc>
        """.trimIndent()

        val outline = listOf("top", "left", "bottom", "right").joinToString("") { stroke(it, 8) }
        val rules = stroke("insideH", 4) + stroke("insideV", 4)
        val direct = "<w:tcBorders>${stroke("top", 4)}</w:tcBorders>"
        val document = """
            <w:document xmlns:w="${PdfFixture.W}"><w:body><w:tbl><w:tblPr>
              <w:tblW w:w="6000" w:type="dxa"/><w:tblBorders>$outline$rules</w:tblBorders>
              <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
            </w:tblPr><w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
              <w:tr>${cell(2000, "Left", """<w:vMerge w:val="restart"/>""")}${cell(4000, "Top", """<w:gridSpan w:val="2"/>""")}</w:tr>
              <w:tr>${cell(2000, "", "<w:vMerge/>")}${cell(2000, "Middle", direct)}${cell(2000, "Right")}</w:tr>
            </w:tbl><w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440"
              w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>
        """.trimIndent()
        parts[part] = document.toByteArray()
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            .blocks.filterIsInstance<PdfTable>().single()
        val merged = table.rows.first().cells.first()
        assertEquals(2, merged.rowSpan)
        assertEquals(1f, merged.borders?.left?.border?.width)
        assertEquals(1f, merged.borders?.bottom?.border?.width)
        val spanning = table.rows.first().cells.last()
        assertEquals(2, spanning.columnSpan)
        assertEquals(.5f, spanning.borders?.bottom?.border?.width)
        assertEquals(1f, spanning.borders?.right?.border?.width)

        val acrossColumnsOnly = document.replace(Regex("<w:vMerge[^>]*?/>"), "")
        val horizontal = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts + (part to acrossColumnsOnly.toByteArray())))
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(2, horizontal.rows.first().cells.last().columnSpan)
        assertEquals(1f, horizontal.rows.first().cells.last().borders?.right?.border?.width)
        assertEquals(.5f, horizontal.rows.first().cells.last().borders?.bottom?.border?.width)

        val header = """<w:tr><w:trPr><w:tblHeader/></w:trPr>${cell(6000, "REPEATGRID", """<w:gridSpan w:val="3"/>""")}</w:tr>"""
        val rowMarkup = document.substringAfter("</w:tblGrid>").substringBefore("</w:tbl>")
        val mergedMargins = """<w:tcMar><w:left w:w="120" w:type="dxa"/><w:right w:w="120" w:type="dxa"/></w:tcMar>"""
        val inheritedMargins = rowMarkup.replace("""<w:vMerge w:val="restart"/>""",
            """<w:vMerge w:val="restart"/>$mergedMargins""")
        val qualified = document.replace("</w:tblGrid>$rowMarkup</w:tbl>",
            "</w:tblGrid>$header${inheritedMargins.repeat(28)}</w:tbl>")
        val repeatedInput = PdfFixture.zip(parts + (part to qualified.toByteArray()))
        val repeated = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(repeatedInput)
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(1, repeated.repeatedHeaderRows)
        assertEquals(.5f, repeated.rows.first().cells.single().borders?.bottom?.border?.width)
        assertEquals(2, repeated.rows[1].cells.first().rowSpan)
        assertEquals(6f, repeated.rows[1].cells.first().margins?.left)
        assertEquals(6f, repeated.rows[1].cells.first().margins?.right)
        Loader.loadPDF(support.generate(repeatedInput, "standard")).use { pdf ->
            org.junit.jupiter.api.Assertions.assertTrue(pdf.numberOfPages > 1)
            for (page in 1..pdf.numberOfPages) {
                val text = PDFTextStripper().also { it.startPage = page; it.endPage = page }.getText(pdf)
                assertEquals(1, Regex("REPEATGRID").findAll(text).count())
            }
        }

        fun tallRow(cells: String) = """<w:tr><w:trPr><w:trHeight w:hRule="atLeast" w:val="3000"/></w:trPr>$cells</w:tr>"""
        val mergedLabel = cell(2000, "MERGELABEL FIRST PAGE", """<w:vMerge w:val="restart"/><w:vAlign w:val="center"/>""")
            .replace("<w:p>", """<w:p><w:bookmarkStart w:id="68" w:name="MergedLabelDestination"/>""")
            .replace("</w:p>", """<w:bookmarkEnd w:id="68"/></w:p>""")
        val firstMerged = tallRow(mergedLabel + cell(4000, "ROW_START", """<w:gridSpan w:val="2"/>"""))
        val continuationRows = (2..7).joinToString("") { row ->
            tallRow(cell(2000, "", "<w:vMerge/>") + cell(2000, "ROW_$row", direct) + cell(2000, "Tail"))
        }
        val acrossPages = document.replace("</w:tblGrid>$rowMarkup</w:tbl>",
            "</w:tblGrid>$header$firstMerged$continuationRows</w:tbl>")
        val multiPageInput = PdfFixture.zip(parts + (part to acrossPages.toByteArray()))
        Loader.loadPDF(support.generate(multiPageInput, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val target = pdf.documentCatalog.findNamedDestinationPage(PDNamedDestination("MergedLabelDestination"))
            assertEquals(0, target.retrievePageNumber())
            for (page in 1..pdf.numberOfPages) {
                val text = PDFTextStripper().also { it.startPage = page; it.endPage = page }.getText(pdf)
                assertEquals(1, Regex("REPEATGRID").findAll(text).count())
                assertEquals(if (page == 1) 1 else 0, Regex("MERGELABEL").findAll(text).count())
                if (page == 2) org.junit.jupiter.api.Assertions.assertTrue("ROW_7" in text)
            }
        }

        val overhanging = acrossPages.replaceFirst("w:right=\"1440\"", "w:right=\"5100\"")
        val overhangingInput = PdfFixture.zip(parts + (part to overhanging.toByteArray()))
        val overhangingTable = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(overhangingInput)
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(15.5f, overhangingTable.rightOverflow)
        Loader.loadPDF(support.generate(overhangingInput, "standard")).use { pdf -> assertEquals(2, pdf.numberOfPages) }
    }

    @Test
    fun `solid table border with an invalid theme role retains a source diagnostic`() {
        val support = NativeWordFeatureSupport(temporary)
        for (invalid in listOf("""w:themeColor="unknownRole"""", """w:themeTint="99"""",
            """w:themeColor="text1" w:themeTint="Z9"""", """w:themeColor="text1" w:themeTint="99" w:themeShade="BF"""")) {
            support.rejectChanged(source, part, "top") { fixture(it, true, """w:color="DE2222" $invalid""") }
        }
    }

    @Test
    fun `a thin inset or outset wins the shared edge against a thicker single line`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val document = parts.getValue(part).decodeToString()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("<w:compatSetting[^>]*w:name=\"compatibilityMode\"[^>]*/>"), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()

        fun paint(left: String, right: String) = Loader.loadPDF(support.generate(
            PdfFixture.zip(parts + (part to sharedEdge(document, left, right).toByteArray())), "standard",
        )).use { PDFRenderer(it).renderImageWithDPI(0, 144f) }

        val dominant = """w:val="single" w:sz="4" w:color="225588" """
        val ordinary = """w:val="single" w:sz="8" w:color="CC4422" """
        val expected = paint(dominant, dominant)
        for (style in listOf("inset", "outset")) {
            val raised = dominant.replace("single", style)
            for ((left, right) in listOf(raised to ordinary, ordinary to raised)) {
                assertImagesMatch(expected, paint(left, right)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }


    @Test
    fun `saved physical auto widths preserve mixed outer rules and internal grid strokes`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val document = parts.getValue(part).decodeToString()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()
        val color = """w:color="237D5F""""
        val fixed = fixture(document, true, color).replace(Regex("<w:(left|right) w:val=.+?/>"), "")
            .replace("""<w:top w:val="single" w:sz="6"""", """<w:top w:val="single" w:sz="18"""")
            .replace("""<w:bottom w:val="single" w:sz="6"""", """<w:bottom w:val="single" w:sz="18"""")
        val automatic = fixed.replace("""<w:tblLayout w:type="fixed"/>""", "")
        fun zip(xml: String) = PdfFixture.zip(parts + (part to xml.toByteArray()))
        fun image(xml: String) = Loader.loadPDF(support.generate(zip(xml), "standard"))
            .use { PDFRenderer(it).renderImageWithDPI(0, 96f) }
        assertImagesMatch(image(fixed), image(automatic)) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        val wrong = automatic.replaceFirst("""<w:tcW w:w="2500"""", """<w:tcW w:w="2490"""")
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(zip(wrong))
        }
    }

    @Test
    fun `a horizontal merge keeps a row style shared by all its columns`() {
        val support = NativeWordFeatureSupport(temporary)
        fun image(source: ByteArray) = Loader.loadPDF(support.generate(source, "standard"))
            .use { PDFRenderer(it).renderImageWithDPI(0, 96f) }

        assertImagesMatch(image(conditionalSpan(support, styled = false)), image(conditionalSpan(support, styled = true))) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        val conflicting = conditionalSpan(support, styled = true, incompatible = true)
        val failure = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }.read(conflicting)
        }
        org.junit.jupiter.api.Assertions.assertEquals("Merged conditional table regions are not qualified", failure.message)
    }

    private fun conditionalSpan(support: NativeWordFeatureSupport, styled: Boolean, incompatible: Boolean = false): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/floating-drawings/control/a4/source.docx")).toMutableMap()
        val styles = "word/styles.xml"
        val shading = """<w:shd w:val="clear" w:color="auto" w:fill="DCEEFA"/>"""
        val row = """<w:tblStylePr w:type="firstRow"><w:rPr><w:b/></w:rPr><w:tcPr>$shading</w:tcPr></w:tblStylePr>"""
        val edge = """<w:tblStylePr w:type="firstCol"><w:tcPr><w:shd w:val="clear" w:fill="D83E21"/></w:tcPr></w:tblStylePr>"""
        val regions = row.takeIf { styled }.orEmpty() + edge.takeIf { incompatible }.orEmpty()
        val style = """<w:style w:type="table" w:styleId="RowTint"><w:name w:val="Row tint"/>$regions</w:style>"""
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$style</w:styles>").toByteArray()
        val settings = "word/settings.xml"
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settings] = parts.getValue(settings).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .let { xml -> if ("</w:compat>" in xml) xml.replace("</w:compat>", "$mode</w:compat>") else xml.replace("</w:settings>", "<w:compat>$mode</w:compat></w:settings>") }.toByteArray()
        val doc = parts.getValue(part).decodeToString()
        val directFill = shading.takeUnless { styled }.orEmpty()
        val directBold = "<w:rPr><w:b/></w:rPr>".takeUnless { styled }.orEmpty()
        val cell = """<w:tc><w:tcPr><w:tcW w:w="2600" w:type="dxa"/></w:tcPr><w:p><w:r><w:t>CELL</w:t></w:r></w:p></w:tc>"""
        val body = """
            <w:body><w:tbl><w:tblPr><w:tblStyle w:val="RowTint"/><w:tblW w:w="5200" w:type="dxa"/>
            <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="90" w:type="dxa"/><w:left w:w="90" w:type="dxa"/><w:bottom w:w="90" w:type="dxa"/><w:right w:w="90" w:type="dxa"/></w:tblCellMar><w:tblLook w:val="04A0"/></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2600"/><w:gridCol w:w="2600"/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:tcW w:w="5200" w:type="dxa"/><w:gridSpan w:val="2"/>$directFill</w:tcPr>
            <w:p><w:r>$directBold<w:t>MERGED_HEADER</w:t></w:r></w:p></w:tc></w:tr><w:tr>$cell$cell</w:tr></w:tbl>
        """.trimIndent()
        parts[part] = (doc.substringBefore("<w:body>") + body + "<w:sectPr>" + doc.substringAfter("<w:sectPr>")).toByteArray()
        return PdfFixture.zip(parts)
    }
    private fun sharedEdge(xml: String, left: String, right: String): String {
        val original = fixture(xml, false, """w:color="000000"""")
        val leftEdge = """<w:tcBorders><w:right $left/></w:tcBorders>"""
        val rightEdge = """<w:tcBorders><w:left $right/></w:tcBorders>"""
        val leftCell = original.substringBefore("</w:tcPr>")
            .replace(Regex("<w:tcBorders>.*?</w:tcBorders>"), leftEdge)
        val second = original.substringAfter("</w:tcPr>")
        return leftCell + "</w:tcPr>" + second.replaceFirst("</w:tcPr>", rightEdge + "</w:tcPr>")
    }

    private fun fixture(xml: String, wholeTable: Boolean, color: String): String {
        fun edge(name: String) = """<w:$name w:val="single" w:sz="6" w:space="0" $color/>"""
        val tableBorders = if (wholeTable) "<w:tblBorders>" +
            listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("", transform = ::edge) + "</w:tblBorders>" else ""
        val cellBorders = if (wholeTable) "" else "<w:tcBorders>" + edge("top") + "</w:tcBorders>"
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="5000"/>$tableBorders<w:tblLayout w:type="fixed"/>""" +
            """<w:tblCellMar><w:top w:w="40" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>""" +
            """<w:bottom w:w="40" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="2500"/><w:gridCol w:w="2500"/></w:tblGrid><w:tr>""" +
            cell("COLOR_EDGE", cellBorders) + cell("OTHER_CELL", "") + "</w:tr></w:tbl>"
        return xml.substringBefore("<w:body>") + "<w:body>$table<w:sectPr>" + xml.substringAfter("<w:sectPr>")
    }

    private fun cell(text: String, edge: String): String =
        """<w:tc><w:tcPr><w:tcW w:w="2500" w:type="dxa"/>$edge</w:tcPr>""" +
            """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>""" +
            "<w:r><w:t>$text</w:t></w:r></w:p></w:tc>"

    private companion object {
        const val source = "/theme-colors/a4/source.docx"
        const val part = "word/document.xml"
        const val theme = "word/theme/theme1.xml"
    }
}
