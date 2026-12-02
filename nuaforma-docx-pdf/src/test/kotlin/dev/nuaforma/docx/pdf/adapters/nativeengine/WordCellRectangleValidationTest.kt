package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfColor
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable

class WordCellRectangleValidationTest {
    private val reader = ConversionXml(GenerationContext())
    private val colors = WordThemeColors(null, ::reject)
    private val rectangle = """
        <w:r xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
          xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
          xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
          xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
          xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape" xmlns:f="urn:foreign">
          <w:drawing><wp:anchor simplePos="0" relativeHeight="1" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/>
            <wp:positionH relativeFrom="column"><wp:posOffset>-12700</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>25400</wp:posOffset></wp:positionV>
            <wp:extent cx="228600" cy="177800"/><wp:wrapNone/>
            <wp:docPr id="25" name="Rectangle"/><wp:cNvGraphicFramePr/>
            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
              <wps:wsp><wps:cNvSpPr/><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="228600" cy="177800"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                <a:solidFill><a:srgbClr val="7F00AA"/></a:solidFill>
                <a:ln w="12700"><a:noFill/></a:ln>
              </wps:spPr><wps:bodyPr rot="0" fromWordArt="0">
                <a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>
              </wps:bodyPr></wps:wsp>
            </a:graphicData></a:graphic>
          </wp:anchor></w:drawing>
        </w:r>
    """.trimIndent()
    private val relative = """<wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>0</wp14:pctWidth></wp14:sizeRelH>"""
    private val validEffect = """<wp:effectExtent l="0" t="0" r="12700" b="0"/>"""
    private val fill = """<a:solidFill><a:srgbClr val="7F00AA"/></a:solidFill>"""

    @Test
    fun `bounded metadata keeps the signed offsets and fill of a borderless rectangle`() {
        val source = rectangle.replace("<wp:wrapNone/>", "<wp:wrapNone/>$validEffect$relative")
        val run = reader.read(source.toByteArray())
        val drawing = run.elements().single()
        assertSame(drawing, WordCellRectangle.drawingFrom(run))
        val value = WordCellRectangle.read(drawing, null, colors, ::reject)
        assertEquals(-1f, value.left)
        assertEquals(2f, value.top)
        assertEquals(18f, value.width)
        assertEquals(14f, value.height)
        assertEquals(PdfColor(127, 0, 170), value.fill)
        assertNull(value.border)
    }

    @Test
    fun `shape candidacy excludes text visible formatting and other shape types`() {
        val variations = listOf(
            "<w:r xmlns" to "<w:r w:rsidR=\"A0000000\" xmlns",
            "<w:drawing>" to "text<w:drawing>",
            "<w:drawing>" to "<w:rPr><w:b/></w:rPr><w:drawing>",
            "<w:drawing>" to "<w:rPr/><w:t>text</w:t><w:drawing>",
            "<w:drawing>" to "<w:t/> <w:drawing>",
            "<w:drawing>" to "<f:rPr/><w:drawing>",
            "<w:drawing>" to "<w:rPr>text</w:rPr><w:drawing>",
            "<wps:spPr>" to "<wps:txbx/><wps:spPr>",
            """prst="rect"""" to """prst="ellipse"""",
        )
        for ((key, replacement) in variations) {
            assertNull(WordCellRectangle.drawingFrom(reader.read(rectangle.replace(key, replacement).toByteArray())), replacement)
        }
    }

    @Test
    fun `drawing validation retains the source error for each invalid shape boundary`() {
        val invalid = listOf(
            Triple("<w:drawing>", "<w:drawing w:rsidR=\"A0000000\">", "Expected one table-cell rectangle drawing"),
            Triple("<w:drawing>", "<w:drawing>text", "Expected one table-cell rectangle drawing"),
            Triple("<w:drawing>", "<w:drawing><wp:simplePos/>", "Expected one table-cell rectangle drawing"),
            Triple("""behindDoc="0"""", """behindDoc="1"""", "must be in-cell foreground"),
            Triple("""layoutInCell="1"""", """layoutInCell="0"""", "must be in-cell foreground"),
            Triple("<wp:wrapNone/>", "text<wp:wrapNone/>", "must be in-cell foreground"),
            Triple("<wp:wrapNone/>", "<wp:wrapSquare/>", "must be in-cell foreground"),
            Triple("<wp:wrapNone/>", "<a:wrapNone/>", "must be in-cell foreground"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone>text</wp:wrapNone>", "Invalid unwrapped"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone wp:variant=\"1\"/>", "Invalid unwrapped"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone><wp:extent/></wp:wrapNone>", "Invalid unwrapped"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone/>$relative$relative", "Duplicate original relative-size metadata"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone/>" + relative.replace(">0<", ">50000<"), "Nonzero relative sizing requires an embedded picture or text frame"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone/>$validEffect$validEffect", "Duplicate table-cell rectangle effect extent"),
            Triple("<wp:wrapNone/>", "<wp:wrapNone/>" + validEffect.replace("12700", "63500"), "effect extent is too large"),
            Triple("""name="Rectangle"""", """name="Rectangle" descr="Text"""", "neutral drawing metadata"),
            Triple("""name="Rectangle"""", """name="Rectangle" f:id="1"""", "neutral drawing metadata"),
            Triple("""name="Rectangle"/>""", """name="Rectangle">text</wp:docPr>""", "neutral drawing metadata"),
            Triple("""name="Rectangle"/>""", """name="Rectangle"><wp:extent/></wp:docPr>""", "neutral drawing metadata"),
            Triple("<wp:cNvGraphicFramePr/>", "<wp:cNvGraphicFramePr>text</wp:cNvGraphicFramePr>", "neutral drawing metadata"),
            Triple("""relativeFrom="column"""", """relativeFrom="column" f:id="1"""", "require explicit column"),
            Triple("""relativeFrom="column">""", """relativeFrom="column">text""", "require explicit column"),
            Triple("""relativeFrom="column">""", """relativeFrom="column"><wp:extent/>""", "require explicit column"),
            Triple("<wp:posOffset>", "<wp:posOffset f:id=\"1\">", "require explicit column"),
            Triple("<wp:posOffset>", "<wp:posOffset><wp:extent/>", "require explicit column"),
            Triple("-12700", "invalid", "Invalid table-cell rectangle offset"),
            Triple("-12700", "-182880001", "Invalid table-cell rectangle offset"),
            Triple(">25400</wp:posOffset>", ">-1</wp:posOffset>", "Invalid table-cell rectangle offset"),
            Triple("<a:graphic>", "<a:graphic f:id=\"1\">", "Expected one unlabelled"),
            Triple("<a:graphic>", "<a:graphic>text", "Expected one unlabelled"),
            Triple("<a:graphic>", "<a:graphic><a:extent/>", "Expected one unlabelled"),
            Triple("<a:graphicData uri=", "<a:graphicData f:id=\"1\" uri=", "Expected one unlabelled"),
            Triple("wordprocessingShape\">", "otherShape\">", "Expected one unlabelled"),
            Triple("<wps:wsp>", "text<wps:wsp>", "Expected one unlabelled"),
            Triple("<wps:wsp>", "<a:extent/><wps:wsp>", "Expected one unlabelled"),
            Triple("<wps:wsp>", "<wps:wsp f:id=\"1\">", "Expected one unlabelled"),
            Triple("<wps:wsp>", "<wps:wsp>text", "Expected one unlabelled"),
            Triple("<wps:wsp>", "<wps:wsp><f:bodyPr/>", "Expected one unlabelled"),
            Triple("<wps:wsp>", "<wps:wsp><wps:txbx/>", "Expected one unlabelled"),
            Triple("<wps:cNvSpPr/>", "<wps:cNvSpPr txBox=\"1\"/>", "Expected one unlabelled"),
            Triple("<wps:spPr>", "<wps:spPr f:id=\"1\">", "paint or geometry"),
            Triple("<wps:spPr>", "<wps:spPr>text", "paint or geometry"),
            Triple("<wps:spPr>", "<wps:spPr><f:noFill/>", "paint or geometry"),
            Triple("<wps:spPr>", "<wps:spPr><a:gradFill/>", "paint or geometry"),
            Triple(fill, "", "require an explicit fill policy"),
            Triple(fill, "<a:noFill/>", "has no paint"),
        )
        assertAll(invalid.map { (before, after, message) -> Executable {
            assertTrue(before in rectangle, before)
            val drawing = reader.read(rectangle.replaceFirst(before, after).toByteArray()).elements().single()
            val error = assertThrows(NativeDocxReadException::class.java, {
                WordCellRectangle.read(drawing, null, colors, ::reject)
            }, after)
            assertTrue(error.message.orEmpty().contains(message), "${error.message} did not contain $message for $after")
        } })
    }

    private fun reject(node: XmlElement, message: String): Nothing =
        throw NativeDocxReadException(message, node.name.localPart)
}
