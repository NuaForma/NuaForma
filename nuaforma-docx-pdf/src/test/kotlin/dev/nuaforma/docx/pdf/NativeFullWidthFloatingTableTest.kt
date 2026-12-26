package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import javax.imageio.ImageIO

class NativeFullWidthFloatingTableTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `the qualified full width text-relative table follows body flow`() {
        val support = NativeWordFeatureSupport(temporary)
        for (automatic in listOf(false, true)) {
            val inline = support.generate(template(support, floating = false, full = true, automatic = automatic), "standard")
            val positioned = support.generate(template(support, floating = true, full = true, automatic = automatic), "standard")
            Loader.loadPDF(inline).use { expected ->
                Loader.loadPDF(positioned).use { actual ->
                    assertEquals(expected.numberOfPages, actual.numberOfPages)
                    for (page in 0 until expected.numberOfPages) {
                        assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(page, 96f),
                            PDFRenderer(actual).renderImageWithDPI(page, 96f)) {
                            pixelTolerance = 0.0
                            allowedDifferentPixelsPercent = 0.0
                            threshold = 1
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `full-width floating tables keep square pictures inside their owning cells`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val relationship = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val drawing = """<w:r><w:drawing xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:r="$relationship">
            <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" layoutInCell="1" behindDoc="0" locked="0" allowOverlap="1" relativeHeight="0">
              <wp:simplePos x="0" y="0"/>
              <wp:positionH relativeFrom="column"><wp:posOffset>1905000</wp:posOffset></wp:positionH>
              <wp:positionV relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionV>
              <wp:extent cx="254000" cy="63500"/><wp:wrapSquare wrapText="bothSides"/>
              <wp:docPr id="50" name="Test logo"/>
              <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic>
                <pic:nvPicPr><pic:cNvPr id="50" name="Test logo"/><pic:cNvPicPr/></pic:nvPicPr>
                <pic:blipFill><a:blip r:embed="cellLogo"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>
                <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="254000" cy="63500"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>
              </pic:pic></a:graphicData></a:graphic>
            </wp:anchor></w:drawing></w:r>"""
        fun input(floating: Boolean): ByteArray {
            val parts = PdfFixture.unzip(template(support, floating, full = true, spareTwips = 0)).toMutableMap()
            parts[part] = parts.getValue(part).decodeToString()
                .replace("<w:r><w:t>FIRST_CELL", "$drawing<w:r><w:t>FIRST_CELL").toByteArray()
            val rels = "word/_rels/document.xml.rels"
            parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>",
                """<Relationship Id="cellLogo" Type="$relationship/image" Target="media/cell-logo.png"/></Relationships>""").toByteArray()
            val types = "[Content_Types].xml"
            val declarations = parts.getValue(types).decodeToString()
            if ("image/png" !in declarations) parts[types] = declarations.replace("</Types>",
                """<Default Extension="png" ContentType="image/png"/></Types>""").toByteArray()
            val logo = BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB)
            parts["word/media/cell-logo.png"] = ByteArrayOutputStream().also { ImageIO.write(logo, "png", it) }.toByteArray()
            return PdfFixture.zip(parts)
        }

        val anchored = input(floating = true)
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(anchored)
            .blocks.filterIsInstance<PdfTable>().single()
        val cell = table.rows.single().cells.first().blocks.single() as PdfParagraph
        assertTrue(cell.anchoredImages.single().anchorAtCellContentTop)
        Loader.loadPDF(support.generate(input(floating = false), "standard")).use { expected ->
            Loader.loadPDF(support.generate(anchored, "standard")).use { actual ->
                val markers = Regex("FIRST_CELL|SECOND_CELL|AFTER_TABLE")
                assertEquals(support.positions(expected, markers), support.positions(actual, markers))
                assertTrue(actual.getPage(0).resources.xObjectNames.any { actual.getPage(0).resources.isImageXObject(it) })
            }
        }
    }

    @Test
    fun `a text-relative fixed table can reserve the line when its side gap stays narrow`() {
        val support = NativeWordFeatureSupport(temporary)
        for (spare in listOf(265, 480)) {
            val inline = support.generate(template(support, floating = false, full = true, spareTwips = spare), "standard")
            val floated = support.generate(template(support, floating = true, full = true, spareTwips = spare), "standard")
            val markers = Regex("BEFORE_TABLE|FIRST_CELL|SECOND_CELL|AFTER_TABLE")
            Loader.loadPDF(inline).use { expected ->
                Loader.loadPDF(floated).use { actual ->
                    val following = support.positions(actual, markers)
                    assertTrue(following.isNotEmpty())
                    assertEquals(support.positions(expected, markers), following)
                }
            }
        }
        val overflow = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(template(support, floating = true, full = true, spareTwips = 600), "standard", overflow)
        }
        assertEquals(0, overflow.size())
        assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().contains("tblpPr"))
    }

    @Test
    fun `a later paragraph-relative picture does not occupy preceding floating table space`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val baseline = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 265)).toMutableMap()
        val relationship = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val rels = "word/_rels/document.xml.rels"
        baseline[rels] = baseline.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="followingLogo" Type="$relationship/image" Target="media/following-logo.png"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        val declarations = baseline.getValue(types).decodeToString()
        if ("image/png" !in declarations) baseline[types] = declarations.replace("</Types>",
            """<Default Extension="png" ContentType="image/png"/></Types>""").toByteArray()
        val logo = BufferedImage(4, 1, BufferedImage.TYPE_INT_RGB)
        baseline["word/media/following-logo.png"] = ByteArrayOutputStream().also { ImageIO.write(logo, "png", it) }.toByteArray()
        fun input(vertical: Int): ByteArray {
            val picture = """<w:drawing xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:r="$relationship">
                <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" layoutInCell="1" behindDoc="0" locked="0" allowOverlap="1" relativeHeight="0">
                    <wp:simplePos x="0" y="0"/>
                    <wp:positionH relativeFrom="margin"><wp:posOffset>2518410</wp:posOffset></wp:positionH>
                    <wp:positionV relativeFrom="paragraph"><wp:posOffset>$vertical</wp:posOffset></wp:positionV>
                    <wp:extent cx="254000" cy="63500"/><wp:wrapSquare wrapText="bothSides"/>
                    <wp:docPr id="50" name="Test logo"/>
                    <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic>
                      <pic:nvPicPr><pic:cNvPr id="50" name="Test logo"/><pic:cNvPicPr/></pic:nvPicPr>
                      <pic:blipFill><a:blip r:embed="followingLogo"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>
                      <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="254000" cy="63500"/></a:xfrm>
                        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>
                    </pic:pic></a:graphicData></a:graphic>
                </wp:anchor>
            </w:drawing>"""
            val document = baseline.getValue(part).decodeToString()
            val after = paragraph("AFTER_TABLE")
            val replaced = document.replace(after, after.replace("<w:r><w:t>", "<w:r>$picture</w:r><w:r><w:t>"))
            return PdfFixture.zip(baseline + (part to replaced.toByteArray()))
        }
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(34925))
        val table = model.blocks.indexOfFirst { it is PdfTable }
        val picture = model.blocks.indexOfFirst { it is PdfParagraph && it.anchoredImages.isNotEmpty() }
        assertTrue(table >= 0 && picture > table)
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(input(-34925), "standard", output)
        }
        assertEquals(0, output.size())
        assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().contains("tblpPr"))
    }

    @Test
    fun `a leading clearing break after a nonwrapping floating table preserves the soft line break`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        fun input(floating: Boolean, clear: String): ByteArray {
            val parts = PdfFixture.unzip(template(support, floating, full = true, spareTwips = 265))
            val source = parts.getValue(part).decodeToString()
            val after = paragraph("AFTER_TABLE")
            val replaced = source.replace(after, after.replace("<w:r><w:t>",
                """<w:r><w:br w:type="textWrapping" w:clear="$clear"/><w:t>"""))
            return PdfFixture.zip(parts + (part to replaced.toByteArray()))
        }
        val controls = Regex("BEFORE_TABLE|FIRST_CELL|SECOND_CELL|AFTER_TABLE")
        val ordinary = support.generate(input(true, "none"), "standard")
        val clearing = support.generate(input(true, "all"), "standard")
        Loader.loadPDF(ordinary).use { expected ->
            Loader.loadPDF(clearing).use { actual ->
                val found = support.positions(actual, controls)
                assertTrue(found.isNotEmpty())
                assertEquals(support.positions(expected, controls), found)
            }
        }
        assertThrows(GenerationException::class.java) {
            support.generate(input(false, "all"), "standard")
        }
        assertThrows(GenerationException::class.java) {
            support.generate(input(true, "left"), "standard")
        }
    }

    @Test
    fun `a narrow floating table still needs actual text wrapping support`() {
        val support = NativeWordFeatureSupport(temporary)
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(template(support, floating = true, full = false), "standard", output)
        }
        assertEquals(0, output.size())
        val diagnostic = failure.diagnostics.single()
        assertEquals("word/document.xml", diagnostic.part)
        assertTrue(diagnostic.sourceContext?.path.orEmpty().contains("tblpPr"))
    }

    @Test
    fun `drawing on an earlier page does not disable sequential margin-anchored tables`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true))
        val document = parts.getValue(part).decodeToString().replace("w:tblpY=\"1\"",
            """w:horzAnchor="margin" w:tblpY="81"""")
        val table = requireNotNull(Regex("""<w:tbl>.*?</w:tbl>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val mark = """<w:p><w:r><w:pict><v:line xmlns:v="urn:schemas-microsoft-com:vml"
            style="position:absolute;mso-position-horizontal-relative:page;mso-position-vertical-relative:page"
            from="80pt,90pt" to="280pt,90pt" strokeweight="1pt" strokecolor="#204060"/></w:pict></w:r></w:p>"""
        val pageBreakBefore = paragraph("BEFORE_TABLE").replace("<w:pPr>", "<w:pPr><w:pageBreakBefore/>")
        val additional = table.replace("FIRST_CELL", "NEXT_CELL").replace("SECOND_CELL", "LAST_CELL")
        val layout = document.replace("<w:body>", "<w:body>$mark").replace(paragraph("BEFORE_TABLE"), pageBreakBefore)
            .replace(table, table + paragraph("") + additional)
        val input = PdfFixture.zip(parts + (part to layout.toByteArray()))
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
        assertEquals(2, model.blocks.filterIsInstance<PdfTable>().count { it.fullWidthAnchorWrap })
        Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val positions = support.positions(pdf, Regex("FIRST_CELL|NEXT_CELL"))
            assertTrue(positions.getValue("2:FIRST_CELL").y < positions.getValue("2:NEXT_CELL").y)
        }
    }

    @Test
    fun `left and centered margin anchors retain their separate table positions`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 12))
        val document = parts.getValue(part).decodeToString().replace("w:tblpY=\"1\"",
            """w:horzAnchor="margin" w:tblpY="81"""")
        val table = requireNotNull(Regex("""<w:tbl>.*?</w:tbl>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val centered = table.replace("w:tblpY=\"81\"", """w:tblpXSpec="center" w:tblpY="81"""")
            .replace("FIRST_CELL", "CENTER_CELL")
        val newPage = paragraph("NEXT_PAGE").replace("<w:pPr>", "<w:pPr><w:pageBreakBefore/>")
        val input = PdfFixture.zip(parts + (part to document.replace(table, table + newPage + centered).toByteArray()))
        val layout = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
        val tables = layout.blocks.filterIsInstance<PdfTable>()
        assertTrue(tables[0].fullWidthAnchorWrap)
        assertEquals(4f, tables[1].textRelativeTopOffset)
        Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val positions = support.positions(pdf, Regex("FIRST_CELL|CENTER_CELL"))
            assertEquals(1, positions.getValue("1:FIRST_CELL").page)
            assertEquals(2, positions.getValue("2:CENTER_CELL").page)
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [4, -160])
    fun `equal width colored rules retain each margin table's saved grid`(spareTwips: Int) {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = spareTwips))
        val document = parts.getValue(part).decodeToString().replace("w:tblpY=\"1\"",
            """w:horzAnchor="margin" w:tblpY="81"""")
        val table = requireNotNull(Regex("""<w:tbl>.*?</w:tbl>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val red = "801020"
        val green = "306040"
        fun border(color: String) = """<w:tcBorders><w:bottom w:val="single" w:sz="4" w:color="$color"/></w:tcBorders>"""
        val colored = table.replaceFirst("</w:tcPr>", border(red) + "</w:tcPr>").let {
            val end = it.lastIndexOf("</w:tcPr>")
            it.substring(0, end) + border(green) + it.substring(end)
        }.replaceFirst("<w:tr>", """<w:tr><w:trPr><w:trHeight w:val="340"/></w:trPr>""")
        val combined = document.replace(table, colored + paragraph("") + colored.replace("FIRST_CELL", "NEXT_CELL"))
        val input = PdfFixture.zip(parts + (part to combined.toByteArray()))
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
        val colors = listOf(PdfColor(128, 16, 32), PdfColor(48, 96, 64))
        model.blocks.filterIsInstance<PdfTable>().let { tables ->
            assertEquals(2, tables.size)
            for (positioned in tables) {
                assertEquals(17f, positioned.rows.single().minimumHeight)
                assertEquals(colors, positioned.rows.single().cells.map { it.borders?.bottom?.border?.color })
                assertEquals(maxOf(0f, -spareTwips / 20f), positioned.rightOverflow, .01f)
            }
        }
        Loader.loadPDF(support.generate(input, "standard")).use { pdf -> assertEquals(1, pdf.numberOfPages) }
    }

    @Test
    fun `text-relative tables preserve signed position bounds and identify incompatible overlap policies`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = template(support, floating = true, full = true)
        val parts = PdfFixture.unzip(source)
        val part = "word/document.xml"
        val xml = parts.getValue(part).decodeToString()
        val anchor = requireNotNull(Regex("""<w:tblpPr\b[^>]*/>""").find(xml)).value

        fun read(document: String) = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts + (part to document.toByteArray())))

        val margin = anchor.replace("w:vertAnchor=", "w:horzAnchor=\"margin\" w:vertAnchor=")
        for ((raw, expected) in listOf("-1" to -.1f, "0" to 0f, "1" to 0f, "41" to 2f, "32767" to 1638.3f)) {
            val table = read(xml.replace(anchor, margin.replace("tblpY=\"1\"", "tblpY=\"$raw\""))).blocks.filterIsInstance<PdfTable>().single()
            assertEquals(expected, table.textRelativeTopOffset)
        }
        assertEquals(0f, read(xml.replace(anchor, margin).replace("<w:tblOverlap w:val=\"never\"/>", ""))
            .blocks.filterIsInstance<PdfTable>().single().textRelativeTopOffset)

        fun rejected(document: String, reason: String) {
            val problem = assertThrows(NativeDocxReadException::class.java) { read(document) }
            assertEquals(part, problem.part)
            assertEquals(reason, problem.message)
        }

        for (raw in listOf("-1440", "32768", "1.5", "2147483648")) {
            rejected(xml.replace(anchor, margin.replace("tblpY=\"1\"", "tblpY=\"$raw\"")), "Invalid text-relative table top offset")
        }
        rejected(xml.replace(anchor, margin.replace(" w:tblpY=\"1\"", "")), "Invalid text-relative table top offset")
        rejected(xml.replace(anchor, ""), "A table overlap rule requires a qualified position")
        rejected(xml.replace("<w:tblOverlap w:val=\"never\"/>", ""), "A full-width text-relative table needs a nonoverlap rule")
        rejected(xml.replace(anchor, margin).replace("w:val=\"never\"", "w:val=\"overlap\""), "Overlapping floating tables are not qualified")
        rejected(xml.replace("w:val=\"never\"", "w:val=\"overlap\""), "Only the qualified nonoverlapping text-relative table position is supported")
        rejected(xml.replace(anchor, margin.replace("180", "181")), "The text-relative horizontal anchor has unsupported positioning or side clearance")
        rejected(xml.replace("w:rightFromText=\"180\"", "w:rightFromText=\"181\""), "Only a qualified text-relative table position is supported")
        rejected(xml.replace("w:vertAnchor=\"text\"", "w:vertAnchor=\"page\""), "Only a qualified text-relative table position is supported")
        rejected(xml.replace(anchor, margin.replace("horzAnchor=\"margin\"", "horzAnchor=\"page\"")), "Unsupported horizontal floating table reference")
    }

    @Test
    fun `a raised table can reflow more than one automatically measured blank line`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true))
        val blank = paragraph("").replace("""w:line="280" w:lineRule="exact"""", """w:line="240" w:lineRule="auto"""")
        val source = parts.getValue(part).decodeToString().replace(paragraph(""), blank.repeat(3))
            .replace("""w:tblpY="1"""", """w:horzAnchor="margin" w:tblpXSpec="left" w:tblpY="1"""")

        fun positions(offset: String): Map<String, NativeWordFeatureSupport.Position> {
            val xml = source.replace("""w:tblpY="1"""", """w:tblpY="$offset"""")
            val input = PdfFixture.zip(parts + (part to xml.toByteArray()))
            return Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            }
        }

        val baseline = positions("1")
        val raised = positions("-460")
        assertEquals(baseline.getValue("BEFORE_TABLE").y, raised.getValue("BEFORE_TABLE").y, .01f)
        val firstCell = raised.getValue("FIRST_CELL").y
        assertTrue(firstCell < baseline.getValue("FIRST_CELL").y)
        assertTrue(firstCell < raised.getValue("AFTER_TABLE").y)
    }

    @Test
    fun `a fixed margin-relative table keeps its physical horizontal offset`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = false))
        val document = parts.getValue(part).decodeToString()

        fun read(offset: String, extra: String = "", anchor: String? = "margin"): PdfTable {
            val horizontal = anchor?.let { """w:horzAnchor="$it" """ }.orEmpty()
            val source = document.replace("w:tblpY=\"1\"", """${horizontal}w:tblpX="$offset" w:tblpY="482" $extra""")
            val input = PdfFixture.zip(parts + (part to source.toByteArray()))
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
                .blocks.filterIsInstance<PdfTable>().single()
        }

        val unshifted = read("0")
        assertEquals(24.05f, unshifted.textRelativeTopOffset)
        for ((twips, points) in listOf("708" to 35.4f, "2400" to 120f)) {
            val expected = unshifted.leftIndent + points
            assertEquals(expected, read(twips).leftIndent, .001f)
            assertEquals(expected, read(twips, anchor = "text").leftIndent, .001f)
            assertEquals(expected, read(twips, anchor = null).leftIndent, .001f)
        }
        for ((twips, expected) in listOf("-1" to "Invalid floating table left offset",
            "32768" to "Invalid floating table left offset",
            "32767" to "Text-relative tables require a fixed left-aligned table inside ordinary body flow")) {
            assertEquals(expected, assertThrows(NativeDocxReadException::class.java) { read(twips) }.message)
        }
        assertThrows(NativeDocxReadException::class.java) { read("40", "w:tblpXSpec=\"center\"") }
        assertThrows(NativeDocxReadException::class.java) { read("40", anchor = "page") }
    }

    @Test
    fun `fixed margin table retains direct horizontal edges on a saved spanning grid`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = false, full = false))
        val document = entries.getValue(part).decodeToString()
        val thin = """w:val="single" w:sz="4" w:color="225588""""
        val hidden = """w:val="nil""""
        val anchor = """<w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="text" w:horzAnchor="margin" w:tblpX="2000" w:tblpY="281"/>"""
        val tableRules = """<w:tblBorders><w:top $thin/><w:left $hidden/><w:right $hidden/></w:tblBorders>"""
        val margins = listOf("top", "left", "bottom", "right").joinToString("") {
            """<w:$it w:type="dxa" w:w="0"/>"""
        }
        fun cell(width: Int, span: String, edge: String, name: String) =
            """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$span<w:tcBorders><w:top $edge/><w:bottom $edge/><w:left $hidden/><w:right $hidden/></w:tcBorders></w:tcPr>${paragraph(name)}</w:tc>"""
        val span = """<w:gridSpan w:val="2"/>"""
        val table = """<w:tbl><w:tblPr>$anchor<w:tblW w:w="0" w:type="auto"/>$tableRules<w:tblLayout w:type="fixed"/>""" +
            "<w:tblCellMar>$margins</w:tblCellMar></w:tblPr>" +
            """<w:tblGrid><w:gridCol w:w="800"/><w:gridCol w:w="200"/><w:gridCol w:w="900"/></w:tblGrid>""" +
            "<w:tr>${cell(800, "", hidden, "A")}${cell(1100, span, hidden, "B")}</w:tr>" +
            "<w:tr>${cell(1000, span, thin, "C")}${cell(900, "", thin, "D")}</w:tr></w:tbl>"
        fun input(markup: String) = PdfFixture.zip(entries +
            (part to (document.substringBefore("<w:body>") + "<w:body>" + paragraph("Before the table") + paragraph("") +
                markup + "<w:sectPr>" + document.substringAfter("<w:sectPr>")).toByteArray()))
        val bytes = input(table)
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(bytes).blocks.filterIsInstance<PdfTable>().single()
        assertEquals(listOf(40f, 10f, 45f), model.columnWidths)
        assertEquals(2, model.rows.last().cells.first().columnSpan)
        assertNull(model.rows.first().cells.first().borders?.top)
        assertEquals(PdfColor(34, 85, 136), model.rows.last().cells.first().borders?.top?.border?.color)
        assertEquals(14f, model.textRelativeTopOffset)
        Loader.loadPDF(support.generate(bytes, "standard")).use { assertEquals(1, it.numberOfPages) }
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(table.replace("1100", "1120")))
        }
    }

    @Test
    fun `page-relative table stays at its physical position while body text flows above it`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val body = entries.getValue(part).decodeToString()
        fun input(y: Int, prefix: String = "", clearance: Int = 180, right: Int = clearance,
                  centered: Boolean = false): ByteArray {
            val alignment = if (centered) """ w:tblpXSpec="center"""" else ""
            val modified = body.replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
                """w:vertAnchor="page" w:horzAnchor="margin" w:tblpY="$y"$alignment""")
                .replace("""w:leftFromText="180" w:rightFromText="180"""",
                    """w:leftFromText="$clearance" w:rightFromText="$right"""")
                .replace("<w:body>", "<w:body>$prefix")
            return PdfFixture.zip(entries + (part to modified.toByteArray()))
        }

        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(3000))
        assertEquals(150f, model.blocks.filterIsInstance<PdfTable>().single().pageRelativeTopOffset)
        val positions = listOf(input(3000), input(3000, paragraph("ADDED")), input(3400),
            input(3000, clearance = 141), input(3000, centered = true)).map { source ->
            Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
                val markers = support.positions(pdf, Regex("FIRST_CELL|AFTER_TABLE"))
                val table = markers.getValue("FIRST_CELL").y
                assertTrue(markers.getValue("AFTER_TABLE").y < table)
                table
            }
        }
        assertEquals(positions[0], positions[1], .001f)
        assertEquals(20f, positions[2] - positions[0], .001f)
        assertEquals(positions[0], positions[3], .001f)
        assertEquals(positions[0], positions[4], .001f)
        val flowMarkers = Regex("BEFORE_TABLE|AFTER_TABLE")
        val referenceFlow = Loader.loadPDF(support.generate(input(3000), "standard")).use { support.positions(it, flowMarkers) }
        Loader.loadPDF(support.generate(input(721), "standard")).use { pdf ->
            assertEquals(referenceFlow, support.positions(pdf, flowMarkers))
            val table = support.positions(pdf, Regex("FIRST_CELL")).getValue("FIRST_CELL")
            assertTrue(table.y < referenceFlow.getValue("BEFORE_TABLE").y)
        }
        fun drawing(top: Int) = """<w:p><w:r><w:pict><v:line xmlns:v="urn:schemas-microsoft-com:vml"
            style="position:absolute;mso-position-horizontal-relative:page;mso-position-vertical-relative:page"
            from="80pt,${top}pt" to="280pt,${top}pt" strokeweight="1pt" strokecolor="#204060"/></w:pict></w:r></w:p>"""
        Loader.loadPDF(support.generate(input(3000, drawing(30)), "standard")).use { pdf ->
            assertEquals(positions[0], support.positions(pdf, Regex("FIRST_CELL")).getValue("FIRST_CELL").y, .001f)
        }
        assertThrows(GenerationException::class.java) { support.generate(input(3000, drawing(153)), "standard") }
        for (invalid in listOf(input(3000, clearance = 141, right = 140), input(3000, clearance = 19))) {
            assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(invalid)
            }
        }
    }

    @Test
    fun `an unpainted full-width table retains its page origin with the default horizontal margin`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val source = template(support, floating = false, full = true)
        val entries = PdfFixture.unzip(source)
        val page = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source).page
        val width = kotlin.math.round((page.width - page.margins.left - page.margins.right) * 20).toInt()
        val document = entries.getValue(part).decodeToString()
        val originalTable = Regex("""<w:tbl>.*?</w:tbl>""", RegexOption.DOT_MATCHES_ALL)
        val borders = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
            """<w:$it w:val="none" w:sz="0" w:space="0" w:color="auto"/>"""
        }

        fun input(horizontal: String): ByteArray {
            val table = """
                <w:tbl><w:tblPr>
                  <w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="page" w:tblpY="2534"$horizontal/>
                  <w:tblW w:type="auto" w:w="0"/><w:tblBorders>$borders</w:tblBorders>
                </w:tblPr><w:tblGrid><w:gridCol w:w="$width"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="387"/></w:trPr><w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>
                  <w:p><w:pPr><w:rPr><w:sz w:val="24"/></w:rPr></w:pPr></w:p>
                </w:tc></w:tr></w:tbl>
            """.trimIndent()
            val content = document.replaceFirst(originalTable, table)
            return PdfFixture.zip(entries + (part to content.toByteArray()))
        }

        for (horizontal in listOf("", """ w:horzAnchor="margin"""")) {
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(horizontal))
            val table = model.blocks.filterIsInstance<PdfTable>().single()
            assertEquals(126.7f, requireNotNull(table.pageRelativeTopOffset), .001f)
            assertEquals(listOf(width / 20f), table.columnWidths)
            assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
            assertNull(table.border)
        }
    }

    @Test
    fun `a positioned nested outline preserves its offset and blank parent lines`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = false, full = true))
        val document = entries.getValue(part).decodeToString()
        val originalTable = Regex("""<w:tbl>.*?</w:tbl>""", RegexOption.DOT_MATCHES_ALL)
        val empty = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:lineRule="exact" w:line="300"/></w:pPr></w:p>"""
        val title = empty.replace("</w:p>", "<w:r><w:t>Nested label</w:t></w:r></w:p>")
        val margins = """<w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>"""
        val boundaries = listOf("top", "left", "bottom", "right").joinToString("") {
            """<w:$it w:val="single" w:sz="4" w:space="0" w:color="36978B"/>"""
        } + listOf("insideH", "insideV").joinToString("") {
            """<w:$it w:val="none" w:sz="0" w:space="0" w:color="auto"/>"""
        }

        fun table(width: Int, properties: String, contents: String) = """
            <w:tbl><w:tblPr>$properties<w:tblW w:type="auto" w:w="0"/>$margins</w:tblPr>
              <w:tblGrid><w:gridCol w:w="$width"/></w:tblGrid>
              <w:tr><w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>$contents</w:tc></w:tr>
            </w:tbl>
            """.trimIndent()

        fun input(top: Int, first: String = empty, innerWidth: Int = 6660): ByteArray {
            val position = """<w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="$top"/>
                <w:tblOverlap w:val="never"/><w:tblBorders>$boundaries</w:tblBorders>"""
            val inner = table(innerWidth, position, title)
            val outer = table(6886, "", first + inner + empty + empty)
            return PdfFixture.zip(entries + (part to document.replaceFirst(originalTable, outer).toByteArray()))
        }

        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(324))
        val outer = model.blocks.filterIsInstance<PdfTable>().single()
        val nested = outer.rows.single().cells.single().blocks.filterIsInstance<PdfTable>().single()
        assertEquals(16.2f, requireNotNull(nested.textRelativeTopOffset), .001f)
        assertEquals(PdfTableWidthPolicy.FIXED, nested.widthPolicy)
        assertEquals(PdfColor(54, 151, 139), nested.border?.color)
        Loader.loadPDF(support.generate(input(324), "standard")).use { output -> assertEquals(1, output.numberOfPages) }
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(324, first = title))
        }
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(324, innerWidth = 6400))
        }
    }

    @Test
    fun `a fixed left page table keeps the saved grid through the right text margin`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"

        fun input(spareTwips: Int, textOffset: Int? = null): ByteArray {
            val entries = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = spareTwips))
            val anchor = if (textOffset == null) """w:vertAnchor="page" w:horzAnchor="margin" w:tblpY="3000""""
                else """w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="$textOffset""""
            val body = entries.getValue(part).decodeToString().replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
                anchor)
            return PdfFixture.zip(entries + (part to body.toByteArray()))
        }

        val valid = input(-720)
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(valid)
        val table = model.blocks.filterIsInstance<PdfTable>().single()
        assertEquals(36f, table.rightOverflow, .001f)
        assertEquals(150f, table.pageRelativeTopOffset)
        Loader.loadPDF(support.generate(valid, "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("FIRST_CELL|SECOND_CELL"))
            assertEquals(table.columnWidths.first(), markers.getValue("SECOND_CELL").x - markers.getValue("FIRST_CELL").x, .01f)
        }
        for (offset in listOf(1, -119)) {
            val textRelative = input(-720, textOffset = offset)
            val lifted = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(textRelative)
                .blocks.filterIsInstance<PdfTable>().single()
            assertEquals(36f, lifted.rightOverflow, .001f)
            assertEquals((offset - 1) / 20f, lifted.textRelativeTopOffset)
            Loader.loadPDF(support.generate(textRelative, "standard")).use { pdf ->
                val markers = support.positions(pdf, Regex("FIRST_CELL|SECOND_CELL"))
                assertEquals(lifted.columnWidths.first(),
                    markers.getValue("SECOND_CELL").x - markers.getValue("FIRST_CELL").x, .01f)
            }
        }
        val invalid = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(-2000))
        }
        assertTrue(invalid.message.orEmpty().contains("Page-relative table exceeds the right page edge"))
        assertTrue(invalid.message.orEmpty().contains("required=") && invalid.message.orEmpty().contains("available="))
    }

    @Test
    fun `a page table can start in the spacing after an ordinary body paragraph`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val body = entries.getValue(part).decodeToString()
        val host = paragraph("GAP_HOST").replace("w:after=\"0\"", "w:after=\"160\"")
        val control = body.replace("<w:tbl>", "$host<w:tbl>")
            .replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
                """w:vertAnchor="page" w:horzAnchor="margin" w:tblpY="2054"""")
        val input = PdfFixture.zip(entries + (part to control.toByteArray()))

        Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
            val positions = support.positions(pdf, Regex("GAP_HOST|FIRST_CELL|AFTER_TABLE"))
            assertEquals(1, pdf.numberOfPages)
            assertEquals(95.9f, positions.getValue("GAP_HOST").y, .2f)
            assertEquals(113.9f, positions.getValue("FIRST_CELL").y, .2f)
            assertTrue(positions.getValue("AFTER_TABLE").y > positions.getValue("FIRST_CELL").y)
        }
    }

    @Test
    fun `a full-width table may start in a clear upper page margin`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val body = entries.getValue(part).decodeToString()
        fun input(y: Int, visiblePrefix: Boolean = false): ByteArray {
            val modified = body.replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
                """w:vertAnchor="page" w:horzAnchor="margin" w:tblpY="$y"""")
                .let { if (visiblePrefix) it else it.replace("BEFORE_TABLE", "") }
            return PdfFixture.zip(entries + (part to modified.toByteArray()))
        }

        val page = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(600)).page
        val insideLeadingBlank = (page.margins.top * 20).toInt() + 10
        val positions = listOf(600, 800, insideLeadingBlank).map { offset ->
            Loader.loadPDF(support.generate(input(offset), "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val markers = support.positions(pdf, Regex("FIRST_CELL|AFTER_TABLE"))
                assertTrue(markers.getValue("AFTER_TABLE").y > markers.getValue("FIRST_CELL").y)
                markers.getValue("FIRST_CELL").y
            }
        }
        assertEquals(10f, positions[1] - positions[0], .001f)
        assertEquals((insideLeadingBlank - 800) / 20f, positions[2] - positions[1], .001f)
        Loader.loadPDF(support.generate(input(insideLeadingBlank, visiblePrefix = true), "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("FIRST_CELL|BEFORE_TABLE"))
            assertTrue(markers.getValue("BEFORE_TABLE").y > markers.getValue("FIRST_CELL").y)
        }
        assertThrows(GenerationException::class.java) { support.generate(input(0), "standard") }
    }

    @Test
    fun `a taller page-top table reserves the first body lines or uses the next page`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val original = entries.getValue(part).decodeToString()
        val first = requireNotNull(Regex("<w:tbl>.*?</w:tbl>", RegexOption.DOT_MATCHES_ALL).find(original)).value
        val row = requireNotNull(Regex("<w:tr>.*?</w:tr>", RegexOption.DOT_MATCHES_ALL).find(first)).value
        fun input(lines: Int, withTable: Boolean = true, anchor: Int = 721, between: Int = 0, textRelative: Boolean = false): ByteArray {
            val relative = if (textRelative) "text" else "page"
            val table = first.replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
                """w:vertAnchor="$relative" w:horzAnchor="margin" w:tblpY="$anchor"""")
                .replace(row, row + row.replace("FIRST_CELL", "NEXT_CELL").replace("SECOND_CELL", "OTHER_CELL").repeat(5))
            val text = (1..lines).joinToString("") { paragraph("BEFORE_$it") }
            val second = if (between == 0) "" else (1..between).joinToString("") { paragraph("BETWEEN_$it") } +
                table.replace("""w:tblpY="$anchor"""", """w:tblpY="6307"""").replace("FIRST_CELL", "SECOND_TABLE")
            val body = original.substringBefore("<w:body>") + "<w:body>" + text + (if (withTable) table else "") + second +
                paragraph("AFTER_TABLE") + "<w:sectPr>" + original.substringAfter("<w:sectPr>")
            return PdfFixture.zip(entries + (part to body.toByteArray()))
        }

        val markers = Regex("BEFORE_1\\b|FIRST_CELL|AFTER_TABLE")
        val baseline = Loader.loadPDF(support.generate(input(8, withTable = false), "standard")).use { support.positions(it, markers) }
        Loader.loadPDF(support.generate(input(8), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val placed = support.positions(pdf, markers)
            assertTrue(placed.getValue("BEFORE_1").y > baseline.getValue("BEFORE_1").y + 20f)
            assertTrue(placed.getValue("FIRST_CELL").y < placed.getValue("BEFORE_1").y)
        }
        val page = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(1)).page
        val nearBottom = ((page.height - page.margins.top - page.margins.bottom) / 14f).toInt() - 1
        Loader.loadPDF(support.generate(input(nearBottom), "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val placed = support.positions(pdf, markers)
            assertEquals(baseline.getValue("BEFORE_1"), placed.getValue("1:BEFORE_1"))
            assertEquals(2, placed.getValue("2:FIRST_CELL").page)
            assertEquals(2, placed.getValue("2:AFTER_TABLE").page)
        }
        Loader.loadPDF(support.generate(input(12, anchor = 3000), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val placed = support.positions(pdf, Regex("BEFORE_1\\b|BEFORE_12\\b|FIRST_CELL"))
            assertEquals(baseline.getValue("BEFORE_1"), placed.getValue("BEFORE_1"))
            assertTrue(placed.getValue("BEFORE_12").y > placed.getValue("FIRST_CELL").y)
        }
        Loader.loadPDF(support.generate(input(10, between = 20), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val placed = support.positions(pdf, Regex("FIRST_CELL|BETWEEN_1\\b|SECOND_TABLE|BETWEEN_20\\b"))
            assertTrue(placed.getValue("FIRST_CELL").y < placed.getValue("BETWEEN_1").y)
            assertTrue(placed.getValue("BETWEEN_1").y < placed.getValue("SECOND_TABLE").y)
            assertTrue(placed.getValue("SECOND_TABLE").y < placed.getValue("BETWEEN_20").y)
        }
        Loader.loadPDF(support.generate(input(6, anchor = -340, textRelative = true), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val placed = support.positions(pdf, Regex("BEFORE_1\\b|BEFORE_4\\b|BEFORE_5\\b|FIRST_CELL|AFTER_TABLE"))
            assertEquals(baseline.getValue("BEFORE_1"), placed.getValue("BEFORE_1"))
            assertTrue(placed.getValue("BEFORE_4").y < placed.getValue("FIRST_CELL").y)
            assertTrue(placed.getValue("FIRST_CELL").y < placed.getValue("BEFORE_5").y)
            assertTrue(placed.getValue("BEFORE_5").y < placed.getValue("AFTER_TABLE").y)
        }
    }

    @Test
    fun `multiple full-width text anchors keep following paragraphs clear of both tables`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val doc = entries.getValue(part).decodeToString().replace("w:vertAnchor=\"text\" w:tblpY=\"1\"",
            """w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="81"""")
        val first = "<w:tbl>" + doc.substringAfter("<w:tbl>").substringBefore("</w:tbl>") + "</w:tbl>"
        val second = first.replace("FIRST_CELL", "NEXT_CELL").replace("SECOND_CELL", "LAST_CELL")
        for (middle in listOf("", paragraph("BETWEEN"))) {
            val body = doc.replace(first, first + middle + second)
            val input = PdfFixture.zip(entries + (part to body.toByteArray()))
            Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val anchors = support.positions(pdf, Regex("FIRST_CELL|BETWEEN|NEXT_CELL|AFTER_TABLE"))
                val y = listOfNotNull(anchors.getValue("FIRST_CELL"), anchors["BETWEEN"],
                    anchors.getValue("NEXT_CELL"), anchors.getValue("AFTER_TABLE")).map { it.y }
                assertTrue(y.zipWithNext().all { (above, below) -> below > above })
            }
        }
    }

    @Test
    fun `neutral automatic row shading preserves the table fill`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = false, full = true))
        val body = entries.getValue(part).decodeToString().replace("<w:tblLayout",
            """<w:shd w:val="clear" w:color="auto" w:fill="000064"/><w:tblLayout""")
        fun input(row: String) = PdfFixture.zip(entries + (part to body.replace("<w:tr>", "<w:tr>$row").toByteArray()))
        val neutral = """<w:tblPrEx><w:shd w:val="clear" w:color="auto" w:fill="auto"/></w:tblPrEx>"""
        Loader.loadPDF(support.generate(input(""), "standard")).use { expected ->
            Loader.loadPDF(support.generate(input(neutral), "standard")).use { actual ->
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        }
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(neutral.replace("w:fill=\"auto\"", "w:fill=\"FFFFFF\"")))
        }
    }

    @Test
    fun `an automatic full-width text anchor retains the exact spanning heading width`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true))
        val original = entries.getValue(part).decodeToString()
        val width = requireNotNull(Regex("""<w:tblW w:w="(\d+)" w:type="dxa"""").find(original)).groupValues[1].toInt()
        val heading = "<w:tr>" + cell(width, "FULL_HEADING").replace("</w:tcPr>", """<w:gridSpan w:val="2"/></w:tcPr>""") + "</w:tr>"
        val candidate = original.replace("<w:tblLayout w:type=\"fixed\"/>", "")
            .replace("</w:tblGrid>", "</w:tblGrid>$heading")
            .replace("w:vertAnchor=\"text\" w:tblpY=\"1\"", """w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="81"""")
        fun input(doc: String) = PdfFixture.zip(entries + (part to doc.toByteArray()))

        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(candidate))
        val table = model.blocks.filterIsInstance<PdfTable>().single()
        assertEquals(PdfTableWidthPolicy.FIXED, table.widthPolicy)
        assertEquals(width / 20f, table.columnWidths.sum(), .001f)
        assertEquals(2, table.rows.first().cells.single().columnSpan)
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(candidate.replace(heading,
                heading.replace("w:w=\"$width\"", "w:w=\"${width - 100}\""))))
        }
    }

    @Test
    fun `a near full margin centered table reserves its height in body flow`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 460))
        val document = parts.getValue(part).decodeToString()
        val positioned = document.replace("w:tblpY=\"1\"", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="124"""")
        val pattern = Regex("BEFORE_TABLE|FIRST_CELL|SECOND_CELL|AFTER_TABLE")
        for (layout in listOf("fixed", "autofit")) {
            val xml = positioned.replace("w:type=\"fixed\"", "w:type=\"$layout\"")
            val input = PdfFixture.zip(parts + (part to xml.toByteArray()))
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
            val table = model.blocks.filterIsInstance<PdfTable>().single()
            assertEquals(6.15f, table.textRelativeTopOffset)
            assertTrue(table.reserveAnchoredTableSpace)
            Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val markers = support.positions(pdf, pattern)
                val before = markers.getValue("BEFORE_TABLE")
                val first = markers.getValue("FIRST_CELL")
                val after = markers.getValue("AFTER_TABLE")
                assertEquals(before.x + 11.5f + table.cellMargins.left, first.x, .2f)
                assertTrue(after.y >= first.y + 13.9f)
                assertEquals(before.x, after.x, .01f)
            }
        }
        val unsupported = PdfFixture.unzip(template(support, floating = true, full = false)).toMutableMap()
        unsupported[part] = unsupported.getValue(part).decodeToString()
            .replace("w:vertAnchor=", """w:horzAnchor="margin" w:tblpXSpec="center" w:vertAnchor=""").toByteArray()
        val output = ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) { support.generate(PdfFixture.zip(unsupported), "standard", output) }
        assertEquals(0, output.size())
    }

    @Test
    fun `margin-centered tables with wider side gaps require blank flow to the next explicit page break`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 1248))
        val document = parts.getValue(part).decodeToString()
            .replace("w:tblpY=\"1\"", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="124"""")
        val breakOnly = """<w:p><w:r><w:br w:type="page"/></w:r></w:p>"""
        val isolated = document.replace("</w:tbl>", "</w:tbl><w:p/>$breakOnly")
        fun bytes(xml: String) = PdfFixture.zip(parts + (part to xml.toByteArray()))

        Loader.loadPDF(support.generate(bytes(isolated), "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            assertEquals(31.2f + 5.4f, markers.getValue("1:FIRST_CELL").x - markers.getValue("1:BEFORE_TABLE").x, .2f)
            assertEquals(1, markers.getValue("1:FIRST_CELL").page)
            assertEquals(2, markers.getValue("2:AFTER_TABLE").page)
        }
        val nearbyText = isolated.replace("<w:p/>$breakOnly", paragraph("NEARBY_TEXT") + breakOnly)
        for (unqualified in listOf(document, nearbyText)) {
            val problem = assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(bytes(unqualified))
            }
            assertEquals(part, problem.part)
            assertEquals("Text-relative tables require a fixed left-aligned table inside ordinary body flow", problem.message)
        }
    }

    @Test
    fun `an unprinted paragraph can flow beside a fixed centered table`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 1248))
        val document = parts.getValue(part).decodeToString()
            .replace("w:tblpY=\"1\"", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="124"""")
        val emptyLine = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:lineRule="exact" w:line="240"/></w:pPr></w:p>"""
        fun input(lines: Int) = PdfFixture.zip(parts + (part to document.replace("</w:tbl>", "</w:tbl>" + emptyLine.repeat(lines)).toByteArray()))
        val buffered = input(5)
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(buffered)
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(31.2f, table.leftIndent, .01f)
        assertEquals(6.15f, table.textRelativeTopOffset)
        assertFalse(table.reserveAnchoredTableSpace)
        Loader.loadPDF(support.generate(buffered, "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            assertTrue(markers.getValue("AFTER_TABLE").y > markers.getValue("FIRST_CELL").y)
        }
        assertThrows(GenerationException::class.java) { support.generate(input(1), "standard") }
    }

    @Test
    fun `one centered floating table stays in its first page sequence before a landscape section`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 460))
        val xml = parts.getValue(part).decodeToString()
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(xml)).value
        val paper = Regex("""<w:pgSz w:w="([0-9]+)" w:h="([0-9]+)"[^>]*/>""")
        val landscape = section.replace(paper) { size ->
            """<w:pgSz w:w="${size.groupValues[2]}" w:h="${size.groupValues[1]}" w:orient="landscape"/>"""
        }
        assertTrue(landscape != section)
        val multiple = xml.replace(section, paragraph("LANDSCAPE_SECTION") + landscape)
            .replace(paragraph("AFTER_TABLE"), paragraph("AFTER_TABLE").replace("</w:pPr>", "$section</w:pPr>"))
        val centered = multiple.replace("""w:tblpY="1"""", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="124"""")
        fun bytes(source: String) = PdfFixture.zip(parts + (part to source.toByteArray()))
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(bytes(centered))
        val table = model.pageSequences.first().blocks.filterIsInstance<PdfTable>().single()
        assertTrue(table.reserveAnchoredTableSpace)
        assertEquals(6.15f, table.textRelativeTopOffset)
        assertTrue(model.pageSequences.last().blocks.none { it is PdfTable })
        Loader.loadPDF(support.generate(bytes(centered), "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val portrait = pdf.getPage(0).mediaBox
            val rotated = pdf.getPage(1).mediaBox
            assertEquals(portrait.width, rotated.height, .01f)
            assertEquals(portrait.height, rotated.width, .01f)
            val markers = support.positions(pdf, Regex("FIRST_CELL|LANDSCAPE_SECTION"))
            assertEquals(1, markers.getValue("1:FIRST_CELL").page)
            assertEquals(2, markers.getValue("2:LANDSCAPE_SECTION").page)
        }
        val uncentered = centered.replace(""" w:tblpXSpec="center"""", "")
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(bytes(uncentered))
        }
    }

    @Test
    fun `a centered colored table uses physical cell widths shared by the rows`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = -1600))
        val base = entries.getValue(part).decodeToString()
        val grid = Regex("""<w:gridCol w:w="(\d+)"/>""").findAll(base).map { it.groupValues[1].toInt() }.toList()
        val actual = listOf(grid[0] + 240, grid[1] - 240)
        fun border(color: String) = """<w:tcBorders><w:top w:val="single" w:sz="4" w:color="$color"/>
            <w:bottom w:val="nil"/><w:left w:val="single" w:sz="4" w:color="A6A6A5"/></w:tcBorders>"""
        val cells = Regex("""<w:tcW w:type="dxa" w:w="\d+"/>""")
        for (layout in listOf("fixed", "autofit")) {
            var column = 0
            val source = base.replace("""w:tblpY="1"""", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="732"""")
                .replace("""w:tblLayout w:type="fixed"""", """w:tblLayout w:type="$layout"""")
                .replace("""<w:gridCol w:w="${grid[1]}"/>""", """<w:gridCol w:w="${grid[1] + 150}"/>""")
                .replace(cells) {
                    val width = actual[column % actual.size]
                    val paint = border(if (column++ % actual.size == 0) "1D4F2B" else "156082")
                    """<w:tcW w:type="dxa" w:w="$width"/>$paint"""
                }
            val input = PdfFixture.zip(entries + (part to source.toByteArray()))
            val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input).blocks.filterIsInstance<PdfTable>().single()
            assertEquals(actual.map { it / 20f }, table.columnWidths)
            Loader.loadPDF(support.generate(input, "standard")).use { pdf -> assertEquals(1, pdf.numberOfPages) }
        }
    }

    @Test
    fun `a centered automatic table retains saved columns when a word cannot fit its preferred column`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val entries = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = -1600))
        val base = entries.getValue(part).decodeToString()
        val grid = Regex("""<w:gridCol w:w="(\d+)"/>""").findAll(base).map { it.groupValues[1].toInt() }.toList()
        val preferred = listOf(1200, grid.sum() - 1200)
        val saved = listOf(2000, grid.sum() - 1850)
        val borders = """<w:tcBorders><w:top w:val="single" w:sz="4" w:color="1D4F2B"/>
            <w:bottom w:val="nil"/><w:left w:val="single" w:sz="4" w:color="A6A6A5"/></w:tcBorders>"""
        val columns = Regex("""<w:gridCol w:w="\d+"/>""")
        val cells = Regex("""<w:tcW w:type="dxa" w:w="\d+"/>""")
        fun source(layout: String, word: String, keepHeading: Boolean = false, nearPageEnd: Boolean = false): ByteArray {
            var column = 0
            var cell = 0
            val heading = if (keepHeading) paragraph("KEEP_HEADING").replace("<w:pPr>", "<w:pPr><w:keepNext/>") else ""
            val earlierText = if (nearPageEnd) paragraph("EARLIER").repeat(43) else ""
            val rowContent = if (nearPageEnd) paragraph("VISIBLE").repeat(16) else ""
            val rowMinimum = if (nearPageEnd) """<w:trPr><w:trHeight w:val="2400" w:hRule="atLeast"/></w:trPr>""" else ""
            val xml = base.replace("w:tblpY=\"1\"", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="732"""")
                .replace("""w:tblLayout w:type="fixed"""", """w:tblLayout w:type="$layout"""")
                .replace("<w:body>", "<w:body>$earlierText")
                .replace("<w:tbl>", "$heading<w:tbl>")
                .replace("<w:tr>", "<w:tr>$rowMinimum")
                .replace(columns) { """<w:gridCol w:w="${saved[column++]}"/>""" }
                .replace(cells) { """<w:tcW w:type="dxa" w:w="${preferred[cell++]}"/>$borders""" }
                .replace("FIRST_CELL", "ORIGIN")
                .replaceFirst("</w:tc>", paragraph(word) + rowContent + "</w:tc>")
            return PdfFixture.zip(entries + (part to xml.toByteArray()))
        }
        fun secondColumnOffset(input: ByteArray): Float =
            Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
                val positions = support.positions(pdf, Regex("ORIGIN|SECOND_CELL"))
                positions.getValue("SECOND_CELL").x - positions.getValue("ORIGIN").x
            }

        assertEquals(60f, secondColumnOffset(source("autofit", "SHORT")), .1f)
        assertEquals(100f, secondColumnOffset(source("autofit", "WWWWWWWW")), .1f)
        assertEquals(100f, secondColumnOffset(source("autofit", "WWWWWWWW", keepHeading = true)), .1f)
        assertEquals(60f, secondColumnOffset(source("autofit", "W".repeat(40))), .1f)
        val laterPage = source("autofit", "WWWWWWWW", keepHeading = true, nearPageEnd = true)
        Loader.loadPDF(support.generate(laterPage, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val positions = support.positions(pdf, Regex("KEEP_HEADING|ORIGIN"))
            assertTrue(positions.getValue("2:KEEP_HEADING").y < positions.getValue("2:ORIGIN").y)
        }
    }

    @Test
    fun `centered anchored tables can occupy both margins while staying within the physical page`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        fun input(spareTwips: Int, layout: String, bordered: Boolean = false): ByteArray {
            val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = spareTwips))
            val xml = parts.getValue(part).decodeToString()
                .replace("""w:tblpY="1"""", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="437"""")
                .replace("""<w:tblLayout w:type="fixed"/>""", """<w:tblLayout w:type="$layout"/>""")
            val sides = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
                """<w:$it w:val="single" w:sz="12" w:color="000000"/>"""
            }
            val styled = if (bordered) xml.replace("</w:tblPr>", "<w:tblBorders>$sides</w:tblBorders></w:tblPr>") else xml
            return PdfFixture.zip(parts + (part to styled.toByteArray()))
        }

        for (layout in listOf("fixed", "autofit")) {
            val source = input(-1_500, layout)
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
            val table = model.blocks.filterIsInstance<PdfTable>().single()
            assertEquals(-37.5f, table.leftIndent, .01f)
            assertEquals(37.5f, table.rightOverflow, .01f)
            assertEquals(21.8f, table.textRelativeTopOffset)
            assertEquals(false, table.reserveAnchoredTableSpace)
            Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
                val before = markers.getValue("BEFORE_TABLE")
                val first = markers.getValue("FIRST_CELL")
                val after = markers.getValue("AFTER_TABLE")
                assertEquals(before.x - 37.5f + table.cellMargins.left, first.x, .2f)
                assertEquals(before.x, after.x, .01f)
                assertTrue(after.y < first.y)
            }
        }
        val borderedSource = input(-1_500, "autofit", bordered = true)
        val bordered = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(borderedSource)
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(-36.75f, bordered.leftIndent, .01f)
        assertEquals(38.25f, bordered.rightOverflow, .01f)
        Loader.loadPDF(support.generate(borderedSource, "standard")).use { assertEquals(1, it.numberOfPages) }
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(-4_000, "fixed"))
        }
    }

    @Test
    fun `full-width wrapping anchors clear colliding body paragraphs and ordinary tables`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = -1_500))
        val xml = parts.getValue(part).decodeToString()
            .replace("""w:tblpY="1"""", """w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="437"""")
        val carrier = paragraph("AFTER_TABLE")
        val ordinaryTable = """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
            </w:tblPr><w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr>${cell(4000, "WRAP_BELOW")}</w:tr></w:tbl>"""
        for (follower in listOf(paragraph("WRAP_BELOW"), ordinaryTable)) {
            val source = PdfFixture.zip(parts + (part to xml.replace(carrier, carrier + follower).toByteArray()))
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
            assertTrue(model.blocks.filterIsInstance<PdfTable>().first().fullWidthAnchorWrap)
            Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE|WRAP_BELOW"))
                assertTrue(markers.getValue("AFTER_TABLE").y < markers.getValue("FIRST_CELL").y)
                assertTrue(markers.getValue("WRAP_BELOW").y >= markers.getValue("FIRST_CELL").y + 13.9f)
            }
        }
    }

    @Test
    fun `a full-width floating table defaults to the left margin and keeps its vertical offset`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = 10))
        val positioned = parts.getValue(part).decodeToString()
            .replace("tblpY=\"1\"", "tblpY=\"149\"")
            .replace("<w:tblOverlap w:val=\"never\"/>", "")
            .replace("w:type=\"fixed\"", "w:type=\"autofit\"")
            .replace(Regex("""<w:tblW w:w="[0-9]+" w:type="dxa"/>"""), """<w:tblW w:w="0" w:type="auto"/>""")
        val input = PdfFixture.zip(parts + (part to positioned.toByteArray()))
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
            .blocks.filterIsInstance<PdfTable>().single()
        assertEquals(0f, table.leftIndent)
        assertEquals(7.4f, table.textRelativeTopOffset)
        assertTrue(table.fullWidthAnchorWrap)
        Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            assertEquals(markers.getValue("BEFORE_TABLE").x + table.cellMargins.left, markers.getValue("FIRST_CELL").x, .2f)
            assertTrue(markers.getValue("FIRST_CELL").y < markers.getValue("AFTER_TABLE").y)
        }
    }

    @Test
    fun `a right-anchored overwide table ends at the right margin with no clipping`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        fun input(spareTwips: Int): ByteArray {
            val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = spareTwips))
            val positioned = parts.getValue(part).decodeToString()
                .replace("w:tblpY=", "w:tblpXSpec=\"right\" w:tblpY=")
                .replace("w:type=\"fixed\"", "w:type=\"autofit\"")
            return PdfFixture.zip(parts + (part to positioned.toByteArray()))
        }
        val source = input(-1_000)
        val reader = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
        val table = reader.read(source).blocks.filterIsInstance<PdfTable>().single()
        assertEquals(-50f, table.leftIndent, .01f)
        assertEquals(0f, table.rightOverflow)
        assertTrue(table.fullWidthAnchorWrap)
        Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            assertEquals(markers.getValue("BEFORE_TABLE").x - 50f + table.cellMargins.left, markers.getValue("FIRST_CELL").x, .2f)
            assertTrue(markers.getValue("FIRST_CELL").y < markers.getValue("AFTER_TABLE").y)
        }
        for (invalid in listOf(-4_000, 1_000)) {
            assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input(invalid))
            }
        }
    }

    @Test
    fun `legacy right aligned anchors retain the extra right cell padding`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val settings = "word/settings.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = -1_000))
        val positioned = parts.getValue(part).decodeToString().replace("w:tblpY=", "w:tblpXSpec=\"right\" w:tblpY=")
        val legacySettings = parts.getValue(settings).decodeToString()
            .replace(Regex("""(w:name="compatibilityMode"[^>]+w:val=")15""")) { match -> match.groupValues[1] + "14" }
        fun source(xml: String) = PdfFixture.zip(parts + (part to xml.toByteArray()) + (settings to legacySettings.toByteArray()))
        val translated = source(positioned)
        val reader = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
        val table = reader.read(translated).blocks.filterIsInstance<PdfTable>().single()
        assertEquals(-44.6f, table.leftIndent, .01f)
        assertEquals(5.4f, table.rightOverflow)
        Loader.loadPDF(support.generate(translated, "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("BEFORE_TABLE|FIRST_CELL|AFTER_TABLE"))
            assertEquals(markers.getValue("BEFORE_TABLE").x - 44.6f + table.cellMargins.left, markers.getValue("FIRST_CELL").x, .2f)
            assertTrue(markers.getValue("FIRST_CELL").y < markers.getValue("AFTER_TABLE").y)
        }
        val changedOffset = source(positioned.replace("w:tblpY=\"1\"", "w:tblpY=\"601\""))
        assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(changedOffset)
        }
    }

    @Test
    fun `an inactive row look mask has no effect without conditional table styles`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val styles = "word/styles.xml"
        val baseline = template(support, floating = false, full = true)
        val parts = PdfFixture.unzip(baseline)
        val document = parts.getValue(part).decodeToString()
        val rowLook = """<w:tblPrEx><w:tblLook w:val="0000" w:firstRow="0" w:noHBand="off"/></w:tblPrEx>"""
        val positioned = document.replace("<w:tr>", "<w:tr>$rowLook")
        fun source(xml: String) = PdfFixture.zip(parts + (part to xml.toByteArray()))
        Loader.loadPDF(support.generate(baseline, "standard")).use { expected ->
            Loader.loadPDF(support.generate(source(positioned), "standard")).use { actual ->
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        val activeMask = source(positioned.replace("w:val=\"0000\"", "w:val=\"0020\""))
        val style = """<w:style w:type="table" w:styleId="RowLookStyle"><w:name w:val="Row look"/>
            <w:tblStylePr w:type="firstRow"><w:rPr><w:b/></w:rPr></w:tblStylePr></w:style>"""
        val conditionalStyles = parts.getValue(styles).decodeToString().replace("</w:styles>", "$style</w:styles>")
        val conditionalTable = positioned.replace("<w:tblPr>", """<w:tblPr><w:tblStyle w:val="RowLookStyle"/>""")
        val activeStyle = PdfFixture.zip(parts + (part to conditionalTable.toByteArray()) + (styles to conditionalStyles.toByteArray()))
        for (invalid in listOf(activeMask, activeStyle)) {
            val problem = assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(invalid)
            }
            assertEquals("A row table-look exception requires an inactive mask and no conditional table styles", problem.message)
        }
    }

    @Test
    fun `legacy floating tables retain skipped leading slots and their remaining cell borders`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val settings = "word/settings.xml"
        val parts = PdfFixture.unzip(template(support, floating = true, full = true, spareTwips = -1_000))
        val base = parts.getValue(part).decodeToString()
            .replace("w:tblpY=", "w:tblpXSpec=\"right\" w:tblpY=")
            .replace("w:type=\"fixed\"", "w:type=\"autofit\"")
        val legacySettings = parts.getValue(settings).decodeToString()
            .replace(Regex("""(w:name="compatibilityMode"[^>]+w:val=")15""")) { match -> match.groupValues[1] + "14" }
        val width = requireNotNull(Regex("""w:gridCol w:w="([0-9]+)"""").find(base)).groupValues[1].toInt()
        val remaining = requireNotNull(Regex("""w:gridCol w:w="([0-9]+)"""").findAll(base).lastOrNull()).groupValues[1].toInt()
        fun source(xml: String) = PdfFixture.zip(parts + (part to xml.toByteArray()) + (settings to legacySettings.toByteArray()))
        val slot = """<w:gridBefore w:val="1"/><w:wBefore w:w="$width" w:type="dxa"/>"""
        val omitted = "<w:tr><w:trPr>$slot</w:trPr>${cell(remaining, "REMAINING_CELL")}</w:tr>"
        val table = base.replace("</w:tbl>", "$omitted</w:tbl>")
        val sides = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
            """<w:$it w:val="single" w:color="000000" w:sz="4"/>"""
        }
        val outline = """<w:tcBorders><w:left w:val="nil"/><w:bottom w:val="single" w:color="000000" w:sz="4"/></w:tcBorders>"""
        val borderedRow = omitted.replace("</w:tcPr>", "$outline</w:tcPr>")
        val bordered = table.replace(omitted, borderedRow).replace("</w:tblPr>", "<w:tblBorders>$sides</w:tblBorders></w:tblPr>")
        val tint = PdfColor(192, 45, 57)
        val colored = bordered.replace(outline, outline.replace("000000", "C02D39"))
        for (variant in listOf(table, bordered, colored)) {
            val input = source(variant)
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
                .blocks.filterIsInstance<PdfTable>().single()
            assertEquals(1, model.rows.last().omittedLeadingColumns)
            assertTrue(model.fullWidthAnchorWrap)
            if (variant == colored) assertEquals(tint, model.rows.last().cells.single().borders?.bottom?.border?.color)
            Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
                val markers = support.positions(pdf, Regex("FIRST_CELL|SECOND_CELL|REMAINING_CELL|AFTER_TABLE"))
                assertEquals(markers.getValue("SECOND_CELL").x, markers.getValue("REMAINING_CELL").x, .1f)
                assertTrue(markers.getValue("REMAINING_CELL").y < markers.getValue("AFTER_TABLE").y)
                if (variant == colored) {
                    val image = PDFRenderer(pdf).renderImageWithDPI(0, 288f)
                    val pixel = Color(tint.red, tint.green, tint.blue).rgb
                    val start = (markers.getValue("REMAINING_CELL").x * 4).toInt()
                    assertTrue((0 until image.height).any { row ->
                        image.getRGB(start, row) == pixel && image.getRGB(start + 40, row) == pixel
                    })
                }
            }
        }
        val wrongWidth = table.replace(slot, slot.replace("w:w=\"$width\"", "w:w=\"${width - 100}\""))
        val wrongBorder = bordered.replace(outline, outline.replace("w:sz=\"4\"", "w:sz=\"16\""))
        for (variant in listOf(wrongWidth, wrongBorder)) {
            assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source(variant))
            }
        }
    }

    private fun template(support: NativeWordFeatureSupport, floating: Boolean, full: Boolean,
        automatic: Boolean = false, spareTwips: Int? = null): ByteArray {
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val part = "word/document.xml"
        val document = parts.getValue(part).decodeToString()

        fun metric(element: String, attribute: String): Int {
            val properties = requireNotNull(Regex("""<w:$element\b[^>]*/>""").find(document)).value
            val value = requireNotNull(Regex("""w:$attribute="([0-9]+)"""").find(properties)).groupValues[1]
            return value.toInt()
        }

        val area = metric("pgSz", "w") - metric("pgMar", "left") - metric("pgMar", "right")
        val width = if (full) area - (spareTwips ?: if (automatic) 20 else 4) else 5200
        val left = width / 2
        val right = width - left
        val clearance = if (automatic) 187 else 180
        val anchor = if (floating) {
            """<w:tblpPr w:leftFromText="$clearance" w:rightFromText="$clearance" w:vertAnchor="text" w:tblpY="1"/><w:tblOverlap w:val="never"/>"""
        } else ""
        val preferred = if (automatic) """<w:tblW w:w="5000" w:type="pct"/>""" else """<w:tblW w:w="$width" w:type="dxa"/>"""
        val layout = if (automatic) "autofit" else "fixed"
        val structure = """<w:tbl><w:tblPr>$anchor$preferred<w:tblInd w:w="0" w:type="dxa"/>""" +
            """<w:tblLayout w:type="$layout"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>""" +
            """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="$left"/><w:gridCol w:w="$right"/></w:tblGrid><w:tr>""" +
            cell(left, "FIRST_CELL") + cell(right, "SECOND_CELL") + "</w:tr></w:tbl>"
        val body = paragraph("BEFORE_TABLE") + paragraph("") + structure + paragraph("AFTER_TABLE")
        parts[part] = (document.substringBefore("<w:body>") + "<w:body>$body<w:sectPr>" + document.substringAfter("<w:sectPr>")).toByteArray()

        val settingsPart = "word/settings.xml"
        val settings = parts.getValue(settingsPart).decodeToString()
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>"""
        parts[settingsPart] = (if ("</w:compat>" in settings) settings.replace("</w:compat>", "$mode</w:compat>")
            else settings.replace("</w:settings>", "<w:compat>$mode</w:compat></w:settings>")).toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun paragraph(text: String) =
        """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>""" +
            "<w:r><w:t>$text</w:t></w:r></w:p>"

    private fun cell(width: Int, text: String) =
        """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/></w:tcPr>""" + paragraph(text) + "</w:tc>"

    private companion object {
        const val source = "/floating-drawings/control/a4/source.docx"
    }
}
