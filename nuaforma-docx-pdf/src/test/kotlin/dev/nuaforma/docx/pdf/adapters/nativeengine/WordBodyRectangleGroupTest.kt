package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordBodyRectangleGroupTest {
    private val page = PdfPage(300f, 400f, PdfMargins(15f, 15f, 15f, 15f))

    private fun shape(x: Int, id: Int, color: String) = """
        <wps:wsp><wps:cNvPr id="$id"/><wps:cNvSpPr/>
          <wps:spPr>
            <a:xfrm><a:off x="$x" y="20"/><a:ext cx="500" cy="400"/></a:xfrm>
            <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
            <a:solidFill><a:srgbClr val="$color"/></a:solidFill>
            <a:ln w="12700"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln>
          </wps:spPr><wps:bodyPr anchorCtr="false"/>
        </wps:wsp>
    """.trimIndent()

    private val source = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
             xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
             xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
             xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
             xmlns:wpg="${WordBodyRectangleGroup.namespace}"
             xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
          <wp:anchor distT="0" distB="0" simplePos="0" relativeHeight="1" behindDoc="0" locked="0" layoutInCell="0" allowOverlap="1">
            <wp:simplePos x="0" y="0"/>
            <wp:positionH relativeFrom="column"><wp:posOffset>190500</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>254000</wp:posOffset></wp:positionV>
            <wp:extent cx="2540000" cy="254000"/><wp:effectExtent l="12700" t="12700" r="12700" b="12700"/>
            <wp:wrapTopAndBottom/><wp:docPr id="1"/>
            <a:graphic><a:graphicData uri="${WordBodyRectangleGroup.namespace}"><wpg:wgp>
              <wpg:grpSpPr bwMode="auto"><a:xfrm>
                <a:off x="0" y="0"/><a:ext cx="2540000" cy="254000"/>
                <a:chOff x="10" y="20"/><a:chExt cx="2000" cy="400"/>
              </a:xfrm></wpg:grpSpPr>
              ${shape(10, 2, "FFFFFF")}
              ${shape(1510, 3, "FF0000")}
            </wpg:wgp></a:graphicData></a:graphic>
            <wp14:sizeRelH relativeFrom="page"><wp14:pctWidth>0</wp14:pctWidth></wp14:sizeRelH>
          </wp:anchor>
        </w:drawing>
    """.trimIndent()

    private fun parse(text: String = source) = ConversionXml(GenerationContext()).read(text.toByteArray())
    private fun reject(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")
    private fun read(text: String = source) = WordBodyRectangleGroup.read(parse(text), page,
        WordThemeColors(null, ::reject), "owner", ::reject)

    @Test
    fun `a fixed rectangle row preserves fills spacing bounds and wrapping as vector artwork`() {
        assertTrue(WordBodyRectangleGroup.matches(parse()))
        val group = read()
        assertEquals(29f, group.left)
        assertEquals(19f, group.top)
        assertEquals(202f, group.width)
        assertEquals(22f, group.height)
        assertEquals(PdfBoxWrap.TOP_BOTTOM, group.wrap)
        assertEquals("owner", group.anchorParagraphId)
        val runs = group.paragraphs.single().runs.filterIsInstance<PdfRectangleRun>()
        assertEquals(listOf(50f, 50f), runs.map { it.width })
        assertEquals(listOf(1f, 100f), runs.map { it.clearance.left })
        assertEquals(listOf(PdfColor(255, 255, 255), PdfColor(255, 0, 0)), runs.map { it.fill })
        assertEquals(listOf(1f, 1f), runs.map { it.border!!.width })
    }

    @Test
    fun `active relative sizes overlapping rectangles and unexpected drawing nodes are rejected`() {
        for (invalid in listOf(source.replace("x=\"1510\"", "x=\"100\""),
            source.replace(">0</wp14:pctWidth>", ">50000</wp14:pctWidth>"),
            source.replace("bwMode=\"auto\"", "bwMode=\"gray\""),
            source.replace("anchorCtr=\"false\"", "anchorCtr=\"true\""),
            source.replace("<wps:bodyPr", "<wps:txbx/><wps:bodyPr"))) {
            assertThrows(IllegalStateException::class.java) { read(invalid) }
        }
    }

    @Test
    fun `rectangular rows retain their paint and cannot escape the declared frame through group metadata`() {
        val inactiveLocks = source.replace("<wpg:wgp>", """<wpg:wgp><wpg:cNvGrpSpPr><a:grpSpLocks noUngrp="1"/></wpg:cNvGrpSpPr>""")
            .replace("<wps:cNvSpPr/>", """<wps:cNvSpPr><a:spLocks noChangeShapeType="true"/></wps:cNvSpPr>""")
            .replace("""<wps:bodyPr anchorCtr="false"/>""", """<wps:bodyPr rot="0" vert="horz" wrap="none"
                anchor="t" upright="true" lIns="0"><a:noAutofit/></wps:bodyPr>""")
        val expected = read()
        val locked = read(inactiveLocks)
        assertEquals(expected.paragraphs.single().runs, locked.paragraphs.single().runs)

        val updates = listOf(
            """relativeFrom="column"""" to """relativeFrom="page"""",
            """relativeFrom="paragraph"""" to """relativeFrom="line"""",
            ">190500</wp:posOffset>" to ">xy</wp:posOffset>",
            ">190500</wp:posOffset>" to ">500000000</wp:posOffset>",
            "<wp:posOffset>" to """<wp:posOffset active="yes">""",
            """simplePos="0"""" to """simplePos="1"""",
            """locked="0"""" to """locked="1"""",
            """behindDoc="0"""" to """behindDoc="1"""",
            "<wp:wrapTopAndBottom/>" to "<wp:wrapNone/>",
            """<wp:docPr id="1"/>""" to """<wp:docPr id="1" active="1"/>""",
            """cy="254000"""" to """cy="1000"""",
            """l="12700"""" to """l="63500"""",
            """<a:off x="0" y="0"/>""" to """<a:off x="1" y="0"/>""",
            """<a:ext cx="2540000" cy="254000"/>""" to """<a:ext cx="1905000" cy="254000"/>""",
            """chExt cx="2000" cy="400"""" to """chExt cx="0" cy="400"""",
            """<a:off x="10" y="20"/>""" to """<a:off x="10" y="21"/>""",
            """<a:ext cx="500" cy="400"/>""" to """<a:ext cx="500" cy="401"/>""",
            """<a:ext cx="500" cy="400"/>""" to """<a:ext cx="0" cy="400"/>""",
            """<a:off x="1510" y="20"/>""" to """<a:off x="1550" y="20"/>""",
            """prst="rect"""" to """prst="ellipse"""",
            "<a:avLst/>" to "<a:avLst><a:gd/></a:avLst>",
            """<wps:bodyPr anchorCtr="false"/>""" to """<wps:bodyPr rot="1"/>""",
            """<wps:bodyPr anchorCtr="false"/>""" to """<wps:bodyPr vert="vert"/>""",
            """<wps:bodyPr anchorCtr="false"/>""" to """<wps:bodyPr lIns="1000000"/>""",
            """<wps:bodyPr anchorCtr="false"/>""" to """<wps:bodyPr><a:spAutoFit/></wps:bodyPr>""",
            """<wps:cNvSpPr/>""" to """<wps:cNvSpPr><a:spLocks active="1"/></wps:cNvSpPr>""",
        )
        for ((original, replacement) in updates) {
            assertThrows(IllegalStateException::class.java, {
                read(source.replaceFirst(original, replacement))
            }, replacement)
        }
    }
}
