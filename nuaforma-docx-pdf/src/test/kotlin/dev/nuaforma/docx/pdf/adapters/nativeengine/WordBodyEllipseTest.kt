package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordBodyEllipseTest {
    private val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val ordering = PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 18)
    private val shape = """
        <wps:wsp xmlns:wps="$wps" xmlns:a="$a">
          <wps:cNvSpPr/>
          <wps:spPr>
            <a:xfrm><a:off x="0" y="0"/><a:ext cx="508000" cy="254000"/></a:xfrm>
            <a:prstGeom prst="ellipse"><a:avLst/></a:prstGeom>
            <a:solidFill><a:srgbClr val="123456"/></a:solidFill>
            <a:ln w="12700"><a:solidFill><a:srgbClr val="789ABC"/></a:solidFill></a:ln>
          </wps:spPr>
          <wps:style>
            <a:lnRef idx="0"><a:schemeClr val="accent1"/></a:lnRef>
            <a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef>
            <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
            <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef>
          </wps:style>
          <wps:bodyPr rot="0" fromWordArt="0">
            <a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>
          </wps:bodyPr>
        </wps:wsp>
    """.trimIndent()

    private fun xml(content: String): XmlElement = ConversionXml(GenerationContext()).read(content.toByteArray())

    private fun reject(node: XmlElement, detail: String): Nothing =
        error("${node.name.localPart}: $detail")

    private fun ellipse(markup: String = shape, left: Float = 50f): PdfTextBox {
        val extent = xml("""<wp:extent xmlns:wp="$wp" cx="508000" cy="254000"/>""")
        return WordBodyEllipse.read(xml(markup), extent, left, 40f, PdfPage(595f, 842f, PdfMargins(60f, 60f, 60f, 60f)),
            ordering, "ellipseHost", PdfTextStyle("regular", 10f), null, WordThemeColors(null, ::reject), ::reject)
    }

    @Test
    fun `fixed oval keeps fill and outline at their saved coordinates`() {
        val ellipse = ellipse()
        assertEquals(49.5f, ellipse.left)
        assertEquals(39.5f, ellipse.top)
        assertEquals(41f, ellipse.width)
        assertEquals(21f, ellipse.height)
        assertEquals(PdfColor(18, 52, 86), ellipse.fill)
        assertEquals(PdfBorder(1f, PdfColor(120, 154, 188)), ellipse.border)
        assertEquals("ellipseHost", ellipse.anchorParagraphId)
        assertEquals(ordering, ellipse.drawingOrder)
        val path = requireNotNull(ellipse.backgroundPath)
        assertEquals(PdfPathPoint(20.5f, .5f), path.start)
        assertEquals(4, path.segments.filterIsInstance<PdfFillPathSegment.CubicTo>().size)
        assertEquals(path.start, path.segments.last().end)
    }

    @Test
    fun `rotated or off-page ellipses fail explicitly`() {
        assertThrows(IllegalStateException::class.java) { ellipse(shape.replace("<a:xfrm>", """<a:xfrm rot="60000">""")) }
        assertThrows(IllegalStateException::class.java) { ellipse(left = .25f) }
    }
}
