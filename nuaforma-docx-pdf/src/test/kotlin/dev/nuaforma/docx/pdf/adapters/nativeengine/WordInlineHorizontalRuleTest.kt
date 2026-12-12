package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfHorizontalRuleInk
import dev.nuaforma.pdf.PdfLineStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordInlineHorizontalRuleTest {
    private val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val extent = """cx="635000" cy="0""""
    private val inline = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="$drawing" xmlns:wps="$wps" xmlns:o="urn:other">
          <wp:inline distT="0"><wp:extent $extent/><wp:docPr id="1" name="Rule" descr="A rule" title="Rule"/>
            <wp:cNvGraphicFramePr/><a:graphic><a:graphicData uri="$wps"><wps:wsp>
              <wps:cNvCnPr/><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext $extent/></a:xfrm>
                <a:prstGeom prst="line"><a:avLst/></a:prstGeom>
                <a:ln w="25400"><a:solidFill><a:srgbClr val="123456"/></a:solidFill></a:ln>
              </wps:spPr><wps:bodyPr/>
            </wps:wsp></a:graphicData></a:graphic>
          </wp:inline>
        </w:drawing>
    """.trimIndent()
    private val themeStyle = """
        <wps:style xmlns:wps="$wps" xmlns:a="$drawing" xmlns:o="urn:other">
          <a:lnRef idx="1"><a:schemeClr val="accent1"/></a:lnRef>
          <a:fillRef idx="0"><a:schemeClr val="accent1"/></a:fillRef>
          <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
          <a:fontRef idx="minor"><a:schemeClr val="tx1"/></a:fontRef>
        </wps:style>
    """.trimIndent()
    private val theme = """
        <a:theme xmlns:a="$drawing"><a:themeElements><a:fmtScheme><a:lnStyleLst>
          <a:ln cap="flat" cmpd="sng" algn="ctr"><a:solidFill/><a:prstDash val="solid"/></a:ln>
        </a:lnStyleLst></a:fmtScheme></a:themeElements></a:theme>
    """.trimIndent()

    private fun xml(text: String) = ConversionXml(GenerationContext()).read(text.toByteArray())
    private fun reject(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")
    private fun read(text: String = inline) = WordInlineHorizontalRule.read(xml(text), null,
        WordThemeColors(null, ::reject), ::reject)

    @Test
    fun `a fixed inline connector uses its declared horizontal advance and direct stroke`() {
        assertTrue(WordInlineHorizontalRule.matches(xml(inline)))
        assertFalse(WordInlineHorizontalRule.matches(xml(inline.replace("""prst="line"""", """prst="rect""""))))
        val rule = read()
        assertEquals(50f, rule.width)
        assertEquals(2f, rule.stroke.width)
        assertEquals(PdfColor(18, 52, 86), rule.stroke.color)
    }

    @Test
    fun `a grouped body stroke keeps independent inline advance and ink coordinates`() {
        val group = WordHeaderDrawingGroup.namespace
        val source = """
            <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="$drawing" xmlns:wps="$wps" xmlns:wpg="$group">
              <wp:inline><wp:extent cx="635000" cy="6350"/>
                <wp:effectExtent l="9525" t="0" r="1270" b="3175"/>
                <a:graphic><a:graphicData uri="$group"><wpg:wgp>
                  <wpg:cNvGrpSpPr><a:grpSpLocks/></wpg:cNvGrpSpPr>
                  <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="635000" cy="6350"/>
                    <a:chOff x="0" y="0"/><a:chExt cx="635000" cy="6350"/></a:xfrm></wpg:grpSpPr>
                  <wps:wsp><wps:cNvSpPr/><wps:spPr>
                    <a:xfrm><a:off x="0" y="3175"/><a:ext cx="635000" cy="1270"/></a:xfrm>
                    <a:custGeom><a:pathLst><a:path w="635000"><a:moveTo><a:pt x="0" y="0"/></a:moveTo>
                      <a:lnTo><a:pt x="622300" y="0"/></a:lnTo></a:path></a:pathLst></a:custGeom>
                    <a:ln w="6350"><a:solidFill><a:srgbClr val="123456"/></a:solidFill><a:prstDash val="sysDash"/></a:ln>
                  </wps:spPr><wps:bodyPr><a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/></wps:bodyPr>
                  </wps:wsp>
                </wpg:wgp></a:graphicData></a:graphic>
              </wp:inline>
            </w:drawing>
        """.trimIndent()

        fun readGroup(markup: String) = WordHeaderDrawingGroup.bodyStroke(xml(markup), WordThemeColors(null, ::reject), ::reject)

        assertTrue(WordHeaderDrawingGroup.matchesBodyStroke(xml(source)))
        val rule = readGroup(source)
        assertEquals(50.85f, rule.advanceWidth, .001f)
        assertEquals(PdfHorizontalRuleInk(1.5f, 49f, .5f), rule.ink)
        assertEquals(PdfColor(18, 52, 86), rule.stroke.color)
        assertEquals(PdfLineStyle.DASHED, rule.stroke.style)
        assertEquals(1.5f, rule.stroke.dashOn)
        assertThrows(IllegalStateException::class.java) { readGroup(source.replace("622300", "635001")) }
        assertThrows(IllegalStateException::class.java) { readGroup(source.replace("textNoShape", "textCircle")) }
    }

    @Test
    fun `contiguous horizontal connectors keep the group's actual stroke and scale`() {
        val group = WordHeaderDrawingGroup.namespace

        fun segment(x: Int, width: Int, color: String = "00AEEF", y: Int = 10) = """
            <wps:wsp><wps:cNvCnPr><a:cxnSpLocks noChangeShapeType="1"/></wps:cNvCnPr>
              <wps:spPr bwMode="auto">
                <a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$width" cy="0"/></a:xfrm>
                <a:prstGeom prst="line"><a:avLst/></a:prstGeom><a:noFill/>
                <a:ln w="12700"><a:solidFill><a:srgbClr val="$color"/></a:solidFill>
                  <a:prstDash val="solid"/><a:round/><a:headEnd/><a:tailEnd/>
                </a:ln>
              </wps:spPr><wps:bodyPr/>
            </wps:wsp>""".trimIndent()

        fun source(first: String, second: String) = """
            <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="$drawing" xmlns:wps="$wps" xmlns:wpg="$group">
              <wp:inline><wp:extent cx="635000" cy="12700"/>
                <wp:effectExtent l="12700" t="635" r="12700" b="6350"/>
                <a:graphic><a:graphicData uri="$group"><wpg:wgp>
                  <wpg:cNvGrpSpPr><a:grpSpLocks/></wpg:cNvGrpSpPr>
                  <wpg:grpSpPr bwMode="auto"><a:xfrm><a:off x="0" y="0"/><a:ext cx="635000" cy="12700"/>
                    <a:chOff x="0" y="0"/><a:chExt cx="1000" cy="20"/></a:xfrm></wpg:grpSpPr>
                  $first$second
                </wpg:wgp></a:graphicData></a:graphic>
              </wp:inline>
            </w:drawing>""".trimIndent()

        fun readGroup(markup: String) = WordHeaderDrawingGroup.bodyStroke(xml(markup), WordThemeColors(null, ::reject), ::reject)

        val first = segment(0, 400)
        val second = segment(400, 600)
        val document = source(first, second)
        assertTrue(WordHeaderDrawingGroup.matchesBodyStroke(xml(document)))
        val rule = readGroup(document)
        assertEquals(52f, rule.advanceWidth, .001f)
        assertEquals(PdfHorizontalRuleInk(1f, 50f, 1f), rule.ink)
        assertEquals(PdfColor(0, 174, 239), rule.stroke.color)
        assertEquals(1f, rule.stroke.width)
        assertEquals(PdfLineStyle.SOLID, rule.stroke.style)
        for (invalid in listOf(segment(401, 599), segment(400, 600, color = "EFAA00"), segment(400, 600, y = 9))) {
            assertThrows(IllegalStateException::class.java) { readGroup(source(first, invalid)) }
        }
    }

    @Test
    fun `active connector placement geometry and effects fail explicitly`() {
        val invalid = listOf(
            inline.replace("<wp:inline ", "<wp:anchor ").replace("</wp:inline>", "</wp:anchor>"),
            inline.replace("<wp:cNvGraphicFramePr/>", "<wp:cNvGraphicFramePr/><wp:cNvGraphicFramePr/>"),
            inline.replace("</w:drawing>", "<w:object/></w:drawing>"),
            inline.replace("""distT="0"""", """distT="12700""""),
            inline.replace("""distT="0"""", """o:distT="0""""),
            inline.replace("""distT="0"""", """other="0""""),
            inline.replace("<wp:extent", "<wp:effectExtent l=\"12700\" t=\"0\" r=\"0\" b=\"0\"/><wp:extent"),
            inline.replace("<wp:cNvGraphicFramePr/>", """<wp:cNvGraphicFramePr id="17"/>"""),
            inline.replace("""name="Rule"""", """x="Rule""""),
            inline.replace("<a:graphic>", """<a:graphic option="1">"""),
            inline.replace("""uri="$wps"""", """uri="urn:other""""),
            inline.replace("<wps:wsp>", """<wps:wsp id="1">"""),
            inline.replace("<wps:bodyPr/>", "<wps:txbx/>"),
            inline.replace("<wps:bodyPr/>", """<wps:bodyPr rot="12"/>"""),
            inline.replace("<wps:cNvCnPr/>", """<wps:cNvCnPr id="2"/>"""),
            inline.replace("<wps:spPr>", "<wps:spPr><a:effectLst/>"),
            inline.replace("<a:xfrm>", """<a:xfrm rot="12">"""),
            inline.replace("""x="0" y="0"""", """x="1" y="0""""),
            inline.replace("635000", "100"),
            inline.replace("""cy="0"""", """cy="12700""""),
            inline.replace("<a:ext $extent/>", """<a:ext cx="12700" cy="0"/>"""),
            inline.replace("<a:avLst/>", "<a:avLst><a:gd/></a:avLst>"),
            inline.replace("<a:ln ", """<a:ln cap="rnd" """),
            inline.replace("</a:ln>", "<a:prstDash val=\"dot\"/></a:ln>"),
        )
        for ((index, malformed) in invalid.withIndex()) {
            assertThrows(IllegalStateException::class.java, { read(malformed) }, "invalid connector case $index")
        }
    }

    @Test
    fun `theme inheritance permits neutral line defaults and rejects a different paint or geometry`() {
        val neutralTheme = xml(theme)
        requireNeutralWordLineStyle(xml(themeStyle), neutralTheme, ::reject)
        requireNeutralWordLineStyle(xml(themeStyle.replace(Regex("<a:lnRef.*?</a:lnRef>"), "")), null, ::reject)

        val invalidStyles = listOf(
            themeStyle.replace("<wps:style ", """<wps:style active="1" """),
            themeStyle.replace("</wps:style>", "text</wps:style>"),
            themeStyle.replace("</wps:style>", """<a:lnRef idx="1"/><a:fillRef idx="0"/></wps:style>"""),
            themeStyle.replace("a:effectRef", "a:missingRef"),
            themeStyle.replace("a:effectRef", "o:effectRef"),
            themeStyle.replace("""idx="1"""", """idx="2""""),
            themeStyle.replace("</a:lnRef>", "<a:srgbClr/></a:lnRef>"),
            themeStyle.replace("</a:lnRef>", "text</a:lnRef>"),
            themeStyle.replace("a:schemeClr", "o:schemeClr"),
            themeStyle.replace("accent1", "accent2"),
            themeStyle.replace("""<a:schemeClr val="accent1"/>""", """<a:schemeClr val="accent1"><a:shade/></a:schemeClr>"""),
            themeStyle.replace("""<a:schemeClr val="accent1"/>""", """<a:schemeClr val="accent1">text</a:schemeClr>"""),
        )
        for (style in invalidStyles) {
            assertThrows(IllegalStateException::class.java) { requireNeutralWordLineStyle(xml(style), neutralTheme, ::reject) }
        }
        val invalidThemes = listOf(
            null,
            theme.replace("a:ln ", "a:noFill ").replace("</a:ln>", "</a:noFill>"),
            theme.replace("flat", "round"),
            theme.replace("sng", "dbl"),
            theme.replace("ctr", "in"),
            theme.replace("solidFill", "noFill"),
            theme.replace("""val="solid"""", """val="dot""""),
            theme.replace("""<a:prstDash val="solid"/>""", """<a:prstDash val="solid"><a:dash/></a:prstDash>"""),
        )
        for (source in invalidThemes) {
            assertThrows(IllegalStateException::class.java) { requireNeutralWordLineStyle(xml(themeStyle), source?.let(::xml), ::reject) }
        }
    }
}
