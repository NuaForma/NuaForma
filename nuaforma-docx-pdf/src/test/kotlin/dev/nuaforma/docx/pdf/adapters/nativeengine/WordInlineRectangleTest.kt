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
          xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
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
    fun `rejects altered transforms visible effects and drawing descriptions`() {
        val malformed = listOf(source.replace("<a:xfrm>", """<a:xfrm rot="1">"""),
            source.replace("<a:noFill/>", "<a:noFill/><a:effectDag/>"),
            source.replace("""name="Rectangle"""", """name="Rectangle" descr="Description""""))
        for (value in malformed) {
            val drawing = reader.read(value.toByteArray())
            assertThrows(NativeDocxReadException::class.java) {
                WordInlineRectangle.read(drawing, null, WordThemeColors(null, ::reject), ::reject)
            }
        }
    }
}
