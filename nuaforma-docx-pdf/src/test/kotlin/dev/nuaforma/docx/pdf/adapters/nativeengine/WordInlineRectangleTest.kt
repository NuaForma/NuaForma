package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfMargins
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordInlineRectangleTest {
    private val reader = ConversionXml(GenerationContext())
    private val source = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
          xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
          xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
          xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:f="urn:foreign">
          <wp:inline distT="0" distB="0" distL="0" distR="0">
            <wp:extent cx="527050" cy="260350"/><wp:effectExtent l="0" t="0" r="25400" b="25400"/>
            <wp:docPr id="1" name="Rectangle"/><wp:cNvGraphicFramePr/>
            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
              <wps:wsp><wps:cNvSpPr/><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="527050" cy="260350"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/>
                <a:ln w="25400"><a:solidFill><a:srgbClr val="1C334E"/></a:solidFill></a:ln>
              </wps:spPr><wps:style>
                <a:lnRef idx="0"><a:schemeClr val="accent1"/></a:lnRef>
                <a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef>
                <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
                <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef>
              </wps:style><wps:bodyPr rot="0" fromWordArt="0" wrap="square">
                <a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>
              </wps:bodyPr></wps:wsp>
            </a:graphicData></a:graphic>
          </wp:inline>
        </w:drawing>
        """.trimIndent()

    private fun reject(node: XmlElement, message: String): Nothing = throw NativeDocxReadException(message, node.name.localPart)

    @Test
    fun `reads rectangular dimensions outline and inline clearance without adding paint`() {
        val drawing = reader.read(source.toByteArray())
        assertTrue(WordInlineRectangle.matches(drawing))
        val rectangle = WordInlineRectangle.read(drawing, null, WordThemeColors(null, ::reject), ::reject)
        assertEquals(41.5f, rectangle.width)
        assertEquals(20.5f, rectangle.height)
        assertEquals(PdfBorder(2f, PdfColor(28, 51, 78)), rectangle.border)
        assertEquals(PdfMargins(0f, 2f, 2f, 0f), rectangle.clearance)
    }

    @Test
    fun `rejects layout changes unsupported by the fixed inline rectangle profile`() {
        val outline = """<a:ln w="25400"><a:solidFill><a:srgbClr val="1C334E"/></a:solidFill></a:ln>"""
        val beforeGeometry = "<a:xfrm>"
        val off = """<a:off x="0" y="0"/>"""
        val adjustments = "<a:avLst/>"
        val invalid = listOf(
            Triple("""distT="0"""", """distT="1"""", "position or distances"),
            Triple("""distT="0"""", """f:distT="0"""", "position or distances"),
            Triple("""distT="0"""", """unknown="0"""", "position or distances"),
            Triple("<wp:extent", "text<wp:extent", "position or distances"),
            Triple("<wp:extent", "<wp:positionH/><wp:extent", "position or distances"),
            Triple("<wp:extent", "<f:graphic/><wp:extent", "position or distances"),
            Triple("""name="Rectangle"/>""", """name="Rectangle" descr="Text"/>""", "neutral drawing metadata"),
            Triple("""name="Rectangle"/>""", """name="Rectangle" f:id="1"/>""", "neutral drawing metadata"),
            Triple("""name="Rectangle"/>""", """name="Rectangle">text</wp:docPr>""", "neutral drawing metadata"),
            Triple("""name="Rectangle"/>""", """name="Rectangle"><wp:extent/></wp:docPr>""", "neutral drawing metadata"),
            Triple("<wp:cNvGraphicFramePr/>", "<wp:cNvGraphicFramePr f:id=\"1\"/>", "graphic metadata"),
            Triple("<wp:cNvGraphicFramePr/>", "<wp:cNvGraphicFramePr>text</wp:cNvGraphicFramePr>", "graphic metadata"),
            Triple("""r="25400"""", """r="50800"""", "outer clearance"),
            Triple("<a:graphic>", "<a:graphic f:id=\"1\">", "graphic content"),
            Triple("<a:graphic>", "<a:graphic>text", "graphic content"),
            Triple("<a:graphic>", "<a:graphic><a:ext/>", "graphic content"),
            Triple("<a:graphicData uri=", "<a:graphicData f:id=\"1\" uri=", "graphic content"),
            Triple("wordprocessingShape\">", "otherShape\">", "graphic content"),
            Triple("<wps:wsp>", "text<wps:wsp>", "graphic content"),
            Triple("<wps:wsp>", "<a:extent/><wps:wsp>", "graphic content"),
            Triple("<wps:wsp>", "<wps:wsp f:id=\"1\">", "unlabelled fixed shape"),
            Triple("<wps:wsp>", "<wps:wsp>text", "unlabelled fixed shape"),
            Triple("<wps:wsp>", "<wps:wsp><wps:txbx/>", "unlabelled fixed shape"),
            Triple("<wps:cNvSpPr/>", "<wps:cNvSpPr txBox=\"1\"/>", "unlabelled fixed shape"),
            Triple("<wps:spPr>", "<wps:spPr f:id=\"1\">", "paint or geometry"),
            Triple("<wps:spPr>", "<wps:spPr>text", "paint or geometry"),
            Triple("<a:noFill/>", "<a:noFill/><a:effectDag/>", "paint or geometry"),
            Triple("<a:noFill/>", "<a:noFill/><f:ln/>", "paint or geometry"),
            Triple("<a:noFill/>", "<a:noFill f:id=\"1\"/>", "explicit noFill"),
            Triple("<a:noFill/>", "<a:noFill>text</a:noFill>", "explicit noFill"),
            Triple(beforeGeometry, """<a:xfrm rot="1">""", "transformation"),
            Triple(beforeGeometry, """<a:xfrm flipH="1">""", "transformation"),
            Triple(beforeGeometry, """<a:xfrm f:rot="0">""", "transformation"),
            Triple(beforeGeometry, "<a:xfrm>text", "transformation"),
            Triple(beforeGeometry, "<a:xfrm><a:extLst/>", "transformation"),
            Triple(off, """<a:off x="0"/>""", "transformation"),
            Triple(off, """<a:off x="1" y="0"/>""", "transformation"),
            Triple(off, """<a:off x="0" y="1"/>""", "transformation"),
            Triple(off, """<a:off x="0" y="0">text</a:off>""", "transformation"),
            Triple("""<a:ext cx="527050" cy="260350"/>""", """<a:ext cx="527050" cy="260350">text</a:ext>""", "transformation"),
            Triple("""<wp:extent cx="527050" cy="260350"/>""", """<wp:extent cx="527050" cy="260350">text</wp:extent>""", "transformation"),
            Triple("""<wp:extent cx="527050" cy="260350"/>""", """<wp:extent cx="527050" cy="260351"/>""", "transformation"),
            Triple("""prst="rect"""", """prst="ellipse"""", "unadjusted rectangle preset"),
            Triple("""prst="rect"""", """prst="rect" f:id="1"""", "unadjusted rectangle preset"),
            Triple(adjustments, "text$adjustments", "unadjusted rectangle preset"),
            Triple(adjustments, "<a:extLst/>$adjustments", "unadjusted rectangle preset"),
            Triple(adjustments, "<a:avLst f:id=\"1\"/>", "unadjusted rectangle preset"),
            Triple(adjustments, "<a:avLst>text</a:avLst>", "unadjusted rectangle preset"),
            Triple(outline, outline.repeat(2), "Duplicate inline rectangle outline"),
        )
        for ((before, after, message) in invalid) {
            assertTrue(before in source, before)
            assertRejected(source.replaceFirst(before, after), message)
        }
        assertRejected(source.replace("527050", "12699").replace("260350", "1269"), "rectangle size")
        assertRejected(source.replace("527050", "12699999"), "exceeds the supported size")
        assertRejected(source.replace("260350", "12699999"), "exceeds the supported size")
        assertRejected(source.replace("527050", "12700001"), "rectangle size")
        assertRejected(source.replace("527050", "unknown"), "rectangle size")
    }

    private fun assertRejected(source: String, message: String) {
        val drawing = reader.read(source.toByteArray())
        val error = assertThrows(NativeDocxReadException::class.java) {
            WordInlineRectangle.read(drawing, null, WordThemeColors(null, ::reject), ::reject)
        }
        assertTrue(error.message.orEmpty().contains(message), "${error.message} did not contain $message")
    }
}
