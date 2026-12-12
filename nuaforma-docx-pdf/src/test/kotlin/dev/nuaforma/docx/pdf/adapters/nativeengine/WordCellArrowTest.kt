package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfPathPoint
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordCellArrowTest {
    private val xml = ConversionXml(GenerationContext())
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"

    private fun reject(node: XmlElement, reason: String): Nothing = throw IllegalArgumentException("${node.name.localPart}: $reason")

    private fun source(rotation: String = "0", wrap: String = "<wp:wrapNone/>", effect: String = "<a:effectLst/>",
                       line: String = "<a:ln><a:noFill/></a:ln>") = xml.read(markup(rotation, wrap, effect, line).encodeToByteArray())

    private fun markup(rotation: String = "0", wrap: String = "<wp:wrapNone/>", effect: String = "<a:effectLst/>",
                       line: String = "<a:ln><a:noFill/></a:ln>") = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                   xmlns:wp="$wp" xmlns:wps="$wps" xmlns:a="$drawing">
          <wp:anchor simplePos="0" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1" relativeHeight="3">
            <wp:simplePos x="0" y="0"/>
            <wp:positionH relativeFrom="column"><wp:posOffset>254000</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>-50800</wp:posOffset></wp:positionV>
            <wp:extent cx="381000" cy="254000"/>$wrap<wp:docPr id="2" name="Arrow"/>
            <a:graphic><a:graphicData uri="$wps"><wps:wsp><wps:cNvSpPr/><wps:spPr>
              <a:xfrm rot="$rotation"><a:off x="0" y="0"/><a:ext cx="381000" cy="254000"/></a:xfrm>
              <a:prstGeom prst="rightArrow"><a:avLst/></a:prstGeom>
              <a:solidFill><a:srgbClr val="4472C4"/></a:solidFill>$line$effect
            </wps:spPr><wps:bodyPr><a:noAutofit/></wps:bodyPr></wps:wsp></a:graphicData></a:graphic>
          </wp:anchor>
        </w:drawing>
    """.trimIndent()

    @Test
    fun `a quarter turn rotates the outline around its declared center`() {
        val colors = WordThemeColors(null, ::reject)
        val original = WordCellArrow.read(source(), null, colors, ::reject)
        val rotated = WordCellArrow.read(source("5400000"), null, colors, ::reject)

        assertTrue(WordCellArrow.matches(source()))
        assertEquals(20f to -4f, original.left to original.top)
        assertEquals(25f to -9f, rotated.left to rotated.top)
        assertEquals(20f to 30f, rotated.width to rotated.height)
        assertEquals(PdfPathPoint(15f, 0f), rotated.path.start)
        assertEquals(PdfPathPoint(10f, 30f), rotated.path.segments[2].end)
        assertEquals(PdfColor(68, 114, 196), rotated.fill)
        assertEquals(PdfDrawingLayer.FOREGROUND, rotated.drawingOrder.layer)
        assertNull(rotated.border)
    }

    @Test
    fun `wrapping arbitrary rotation and nonempty effects remain unqualified`() {
        val colors = WordThemeColors(null, ::reject)
        for (drawing in listOf(source(rotation = "60000"), source(wrap = "<wp:wrapSquare wrapText=\"bothSides\"/>"),
            source(effect = "<a:effectLst><a:glow rad=\"1000\"/></a:effectLst>"))) {
            assertThrows(IllegalArgumentException::class.java) { WordCellArrow.read(drawing, null, colors, ::reject) }
        }
    }

    @Test
    fun `an opaque RGB shade follows Word linear light values on an arrow outline`() {
        val line = """<a:ln w="12700"><a:solidFill><a:srgbClr val="4472C4"><a:shade val="50000"/></a:srgbClr></a:solidFill></a:ln>"""
        val result = WordCellArrow.read(source(line = line), null, WordThemeColors(null, ::reject), ::reject)
        assertEquals(1f, result.border?.width)
        assertEquals(PdfColor(47, 82, 143), result.border?.color)
    }

    @Test
    fun `a shaded theme outline uses its reference color and a solid theme fill`() {
        val line = """<a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln>"""
        val theme = xml.read("""<a:theme xmlns:a="$drawing"><a:themeElements>
            <a:clrScheme><a:accent1><a:srgbClr val="4472C4"/></a:accent1></a:clrScheme>
            <a:fmtScheme><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
            <a:lnStyleLst>$line$line$line</a:lnStyleLst></a:fmtScheme></a:themeElements></a:theme>""".encodeToByteArray())
        val style = """<wps:style><a:lnRef idx="2"><a:schemeClr val="accent1"><a:shade val="50000"/></a:schemeClr></a:lnRef>
            <a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef><a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
            <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef></wps:style>"""
        val shape = markup(line = "").replace("""<a:solidFill><a:srgbClr val="4472C4"/></a:solidFill>""", "")
            .replace("<wps:bodyPr>", "$style<wps:bodyPr>")
        val colors = WordThemeColors(theme, ::reject)
        val result = WordCellArrow.read(xml.read(shape.encodeToByteArray()), theme, colors, ::reject)

        assertEquals(PdfColor(68, 114, 196), result.fill)
        assertEquals(PdfColor(47, 82, 143), result.border?.color)
        assertThrows(IllegalArgumentException::class.java) {
            WordCellArrow.read(xml.read(shape.replace("a:shade", "a:alpha").encodeToByteArray()), theme, colors, ::reject)
        }
    }

    @Test
    fun `text properties saved on the separate drawing run preserve the surrounding cell text`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val original = parts.getValue(name).decodeToString()
        val section = Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(original)!!.value
        val body = """<w:body><w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>Start</w:t></w:r><w:r><w:rPr><w:i/><w:lang w:val="en-GB"/></w:rPr>${markup()}</w:r>
            <w:r><w:t>End</w:t></w:r></w:p></w:tc></w:tr></w:tbl>$section</w:body>"""
        parts[name] = original.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { body }.encodeToByteArray()
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val table = document.pageSequences.single().blocks.single() as PdfTable
        val paragraph = table.rows.single().cells.single().blocks.single() as PdfParagraph

        assertEquals("StartEnd", paragraph.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        assertEquals(1, paragraph.cellPaths.size)
    }
}
