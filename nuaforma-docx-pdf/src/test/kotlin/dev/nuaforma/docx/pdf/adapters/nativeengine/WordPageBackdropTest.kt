package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordPageBackdropTest {
    private val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val context = GenerationContext()
    private val page = PdfPage(595f, 842f, PdfMargins(72f, 72f, 72f, 72f))
    private val rectangle = """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>"""
    private val polygon = """
        <a:custGeom><a:pathLst><a:path w="1000" h="1000"><a:moveTo><a:pt x="0" y="0"/></a:moveTo>
          <a:lnTo><a:pt x="1000" y="0"/></a:lnTo><a:lnTo><a:pt x="600" y="1000"/></a:lnTo>
          <a:lnTo><a:pt x="0" y="1000"/></a:lnTo><a:close/></a:path></a:pathLst></a:custGeom>
    """.trimIndent()
    private val stroke = """<a:ln w="12700"><a:solidFill><a:srgbClr val="202040"/></a:solidFill></a:ln>"""

    private fun reject(node: XmlElement, message: String): Nothing =
        throw NativeDocxReadException(message, node.name.localPart)

    private fun backdrop(geometry: String, line: String = "", left: Float = 0f, width: Float = 500f,
                         height: Float = 846f, bodyTop: Float? = null): PdfTextBox {
        val xml = ConversionXml(context)
        val cx = (width * 12_700f).toInt()
        val cy = (height * 12_700f).toInt()
        val shape = xml.read("""
            <wps:wsp xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape" xmlns:a="$a">
              <wps:cNvSpPr/><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
                $geometry<a:solidFill><a:srgbClr val="CE132C"/></a:solidFill>$line
              </wps:spPr>${if (bodyTop == null) "" else """<wps:style>
                <a:lnRef idx="2"><a:schemeClr val="accent1"/></a:lnRef>
                <a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef>
                <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
                <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef>
              </wps:style>"""}<wps:bodyPr rot="0" fromWordArt="0">
                <a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>
              </wps:bodyPr>
            </wps:wsp>""".trimIndent().toByteArray())
        val extent = xml.read("""<wp:extent xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            cx="$cx" cy="$cy"/>""".toByteArray())
        val order = PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 1)
        val style = PdfTextStyle("regular", 10f)
        val colors = WordThemeColors(null, ::reject)
        return if (bodyTop == null) WordPageBackdrop.read(shape, extent, left, width, height, page, order, style, null, colors, ::reject)
        else WordPageBackdrop.readBodyRectangle(shape, extent, left, bodyTop, width, height, page, order, "heading", style, colors, ::reject)
    }

    @Test
    fun `a body backdrop retains its signed anchor offset and explicit fill`() {
        val noStroke = "<a:ln><a:noFill/></a:ln>"
        val box = backdrop(rectangle, noStroke, left = 31f, height = 420f, bodyTop = -24f)
        assertEquals("heading", box.anchorParagraphId)
        assertEquals(PdfBoxAnchor.PARAGRAPH, box.anchor)
        assertEquals(-24f, box.top)
        assertEquals(PdfColor(206, 19, 44), box.fill)
        assertNull(box.border)
        assertThrows(NativeDocxReadException::class.java) { backdrop(rectangle, stroke, height = 420f, bodyTop = -24f) }
    }

    @Test
    fun `a clipped rectangle keeps the top and left stroke without adding a stroke at a cut edge`() {
        val box = backdrop(rectangle, stroke, left = 5f, width = 595f)
        assertEquals(590.5f, box.width)
        assertEquals(842f, box.height)
        assertEquals(PdfColor(206, 19, 44), box.fill)
        assertNull(box.border)
        val strokes = box.paragraphs.single().lines
        assertEquals(listOf(590.5f to .25f, .5f to 842f), strokes.map { it.toX to it.toY })
        assertEquals(listOf(.5f, 1f), strokes.map { it.stroke.width })
        assertTrue(strokes.all { it.stroke.color == PdfColor(32, 32, 64) })
        assertTrue(strokes.none { it.behindText })
    }

    @Test
    fun `a diagonal edge intersects the physical bottom where Word cuts the artwork`() {
        val box = backdrop(polygon)
        val points = requireNotNull(box.backgroundPath).let { listOf(it.start) + it.segments.map { edge -> edge.end } }
        assertEquals(4, points.size)
        assertTrue(points.all { it.y in 0f..842f })
        assertEquals(500f - 200f * 842f / 846f, points.single { it.y == 842f && it.x > 0f }.x, .001f)
        assertThrows(NativeDocxReadException::class.java) { backdrop(polygon, stroke) }
        assertThrows(NativeDocxReadException::class.java) { backdrop(polygon, height = 870f) }
    }

    @Test
    fun `one saved coordinate unit can round back to the exact edge`() {
        val morePrecise = polygon.replace("w=\"1000\"", "w=\"1000000\"")
            .replace("x=\"1000\"", "x=\"1000001\"").replace("x=\"600\"", "x=\"600000\"")
        val path = requireNotNull(backdrop(morePrecise).backgroundPath)
        assertTrue(path.segments.any { it.end.x == 500f })
        assertThrows(NativeDocxReadException::class.java) { backdrop(morePrecise.replace("1000001", "1000002")) }
    }

    @Test
    fun `strokes are painted on edges that remain visible and active geometry is rejected`() {
        val full = backdrop(rectangle, stroke, left = 5f, height = 842f)
        val lines = full.paragraphs.single().lines
        assertEquals(4, lines.size)
        assertEquals(listOf(.5f, 1f, 1f, .5f), lines.map { it.stroke.width })
        assertEquals(841.75f, lines.last().toY)
        assertNull(backdrop(rectangle).backgroundPath)
        val outside = listOf<() -> Unit>(
            { backdrop(rectangle, left = -.01f) },
            { backdrop(rectangle, left = 12.01f) },
            { backdrop(rectangle, width = 446f) },
            { backdrop(rectangle, left = 12f, width = 600f) },
            { backdrop(rectangle, height = 841f) },
            { backdrop(rectangle, stroke.replace("12700", "63500")) },
            { backdrop(rectangle, stroke.replace("12700", "1270")) },
            { backdrop(rectangle + polygon) },
            { backdrop("") },
            { backdrop(rectangle.replace("rect", "roundRect")) },
            { backdrop(rectangle.replace("<a:avLst/>", "<a:gd/>")) },
            { backdrop(rectangle.replace("<a:avLst/>", "<a:avLst><a:gd/></a:avLst>")) },
            { backdrop(rectangle.replace("<a:avLst/>", "<a:avLst>text</a:avLst>")) },
            { backdrop(polygon.replace("""<a:lnTo><a:pt x="1000" y="0"/></a:lnTo>""",
                """<a:cubicBezTo><a:pt x="400" y="0"/><a:pt x="600" y="0"/><a:pt x="1000" y="0"/></a:cubicBezTo>""")) },
        )
        for (invalid in outside) {
            assertThrows(NativeDocxReadException::class.java) { invalid() }
        }
    }

    @Test
    fun `the clipped outline and fill paint on the physical page`() {
        val box = backdrop(rectangle, stroke, left = 5f, width = 595f)
        val glyphs = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf"))
            .use { it.readBytes() }
        val rendered = PdfEngine().render(PdfDocument(page, listOf(box)), listOf(PdfFont("regular", glyphs)))
        Loader.loadPDF(rendered).use { pdf ->
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            assertEquals(0xFFFFFF, image.getRGB(7, 100) and 0xFFFFFF)
            assertEquals(0x202040, image.getRGB(10, 100) and 0xFFFFFF)
            assertEquals(0xCE132C, image.getRGB(100, 100) and 0xFFFFFF)
            assertEquals(0xCE132C, image.getRGB(image.width - 1, image.height - 1) and 0xFFFFFF)
        }
    }
}
