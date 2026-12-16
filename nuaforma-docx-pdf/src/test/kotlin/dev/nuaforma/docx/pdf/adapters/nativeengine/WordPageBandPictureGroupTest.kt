package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordPageBandPictureGroupTest {
    private val page = PdfPage(600f, 800f, PdfMargins(90f, 54f, 60f, 72f))
    private val xml = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"
            xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
            xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
          <wp:anchor simplePos="0" relativeHeight="1" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/>
            <wp:positionH relativeFrom="column"><wp:align>center</wp:align></wp:positionH>
            <wp:positionV relativeFrom="page"><wp:posOffset>254000</wp:posOffset></wp:positionV>
            <wp:extent cx="2286000" cy="381000"/><wp:wrapSquare wrapText="bothSides"/><wp:docPr id="1"/>
            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
              <wpg:wgp><wpg:grpSpPr><a:xfrm>
                <a:off x="0" y="0"/><a:ext cx="2286000" cy="381000"/>
                <a:chOff x="11" y="22"/><a:chExt cx="180" cy="30"/>
              </a:xfrm></wpg:grpSpPr>
              <pic:pic><pic:spPr><a:xfrm><a:off x="31" y="27"/><a:ext cx="80" cy="20"/></a:xfrm></pic:spPr></pic:pic>
              </wpg:wgp>
            </a:graphicData></a:graphic>
          </wp:anchor>
        </w:drawing>
    """.trimIndent()

    private fun parse(markup: String) = ConversionXml(GenerationContext()).read(markup.toByteArray())

    private fun read(markup: String) = WordPageBandPictureGroup.read(parse(markup), { _, _ -> }, page) { _, message ->
        throw IllegalArgumentException(message)
    }

    @Test
    fun `centered header group resolves pictures in its saved coordinate space`() {
        assertTrue(WordPageBandPictureGroup.matchesHeader(parse(xml)))
        val group = read(xml)
        val picture = group.pictures.single()
        assertEquals((page.width + page.margins.left - page.margins.right - 180f) / 2f, group.left)
        assertEquals(20f, group.top)
        assertEquals(listOf(20f, 5f, 80f, 20f), listOf(picture.left, picture.top, picture.width, picture.height))
    }

    @Test
    fun `a nested picture group uses its own origin and preserves its parent placement`() {
        val nested = xml.replace("<pic:pic>", """
            <wpg:grpSp><wpg:grpSpPr><a:xfrm>
              <a:off x="31" y="27"/><a:ext cx="80" cy="20"/>
              <a:chOff x="100" y="200"/><a:chExt cx="160" cy="40"/>
            </a:xfrm></wpg:grpSpPr><pic:pic>
        """.trimIndent()).replace("</pic:pic>", "</pic:pic></wpg:grpSp>")
            .replace("""<pic:spPr><a:xfrm><a:off x="31" y="27"/><a:ext cx="80" cy="20"/>""",
                """<pic:spPr><a:xfrm><a:off x="100" y="200"/><a:ext cx="160" cy="40"/>""")
        assertTrue(WordPageBandPictureGroup.matchesHeader(parse(nested)))
        fun rectangle(markup: String) = read(markup).pictures.single().let { listOf(it.left, it.top, it.width, it.height) }
        assertEquals(rectangle(xml), rectangle(nested))
        val overflow = nested.replace("""<a:off x="100" y="200"/><a:ext cx="160" cy="40"/>""",
            """<a:off x="101" y="200"/><a:ext cx="160" cy="40"/>""")
        assertThrows(IllegalArgumentException::class.java) { read(overflow) }
    }

    @Test
    fun `a grouped rule is page-relative and retains its explicit width and color`() {
        val rule = """<wps:wsp><wps:cNvCnPr/><wps:spPr>
            <a:xfrm rot="10800000" flipV="1"><a:off x="31" y="49"/><a:ext cx="40" cy="0"/></a:xfrm>
            <a:prstGeom prst="line"><a:avLst/></a:prstGeom><a:noFill/>
            <a:ln w="19050"><a:solidFill><a:srgbClr val="126433"/></a:solidFill><a:round/></a:ln>
            </wps:spPr><wps:bodyPr/></wps:wsp>""".trimIndent()
        val mixed = xml.replace("</wpg:wgp>", rule + "</wpg:wgp>")
        assertTrue(WordPageBandPictureGroup.matchesHeader(parse(mixed)))
        val line = read(mixed).rules.single()
        assertTrue(line.pageX && line.pageY)
        assertEquals(listOf(239f, 47f, 279f, 47f), listOf(line.fromX, line.fromY, line.toX, line.toY))
        assertEquals(1.5f, line.stroke.width)
        assertEquals(PdfColor(18, 100, 51), line.stroke.color)
        val savedPaint = """<a:effectLst/><a:extLst xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main">
            <a:ext uri="{909E8E84-426E-40DD-AFC4-6F175D3DCCD1}"><a14:hiddenFill><a:noFill/></a14:hiddenFill></a:ext>
            <a:ext uri="{AF507438-7753-43E0-B8FC-AC1667EBCBE1}"><a14:hiddenEffects><a:effectLst/></a14:hiddenEffects></a:ext>
            </a:extLst>""".trimIndent()
        val withSaved = mixed.replace("</a:ln>", "</a:ln>$savedPaint")
        assertEquals(line, read(withSaved).rules.single())
        assertThrows(IllegalArgumentException::class.java) {
            read(withSaved.replace("<a14:hiddenEffects><a:effectLst/>", "<a14:hiddenEffects><a:effectLst><a:outerShdw/></a:effectLst>"))
        }
        val shadow = """<a:outerShdw dist="35921" dir="2700000" algn="ctr" rotWithShape="0">
            <a:srgbClr val="CCCCCC"/></a:outerShdw>""".trimIndent()
        val withShadow = withSaved.replace("<a14:hiddenEffects><a:effectLst/>", "<a14:hiddenEffects><a:effectLst>$shadow</a:effectLst>")
        assertEquals(line, read(withShadow).rules.single())
        val overlapping = read(mixed.replace("""y="49"""", """y="35""""))
        assertEquals(1, overlapping.rules.single().drawingOrder?.groupMemberOrder)
        assertEquals(0, overlapping.pictures.first().memberIndex)
        for (invalid in listOf(
            withShadow.replaceFirst("<a:effectLst/>", "<a:effectLst>$shadow</a:effectLst>"),
            withShadow.replace("35921", "-1"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
        for (invalid in listOf(
            mixed.replace("""cx="40" cy="0"""", """cx="40" cy="1""""),
            mixed.replace("<a:round/>", """<a:headEnd type="triangle"/>"""),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
    }

    @Test
    fun `a grouped textbox keeps its strict print bounds and physical text padding`() {
        val box = """<wps:wsp><wps:cNvSpPr txBox="1"><a:spLocks noChangeArrowheads="1"/></wps:cNvSpPr>
            <wps:spPr bwMode="auto"><a:xfrm><a:off x="124" y="24"/><a:ext cx="51" cy="24"/></a:xfrm>
            <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:solidFill><a:srgbClr val="E9EFD0"/></a:solidFill>
            <a:ln><a:noFill/></a:ln><a:effectLst/><a:extLst/></wps:spPr>
            <wps:txbx><w:txbxContent><w:p><w:r><w:t>Header label</w:t></w:r></w:p></w:txbxContent></wps:txbx>
            <wps:bodyPr upright="1" lIns="36195" tIns="36195" rIns="36195" bIns="36195"><a:noAutofit/></wps:bodyPr>
            </wps:wsp>""".trimIndent()
        val mixed = xml.replace("</wpg:wgp>", box + "</wpg:wgp>")
        assertTrue(WordPageBandPictureGroup.matchesHeader(parse(mixed)))
        val frame = read(mixed).frames.single().geometry
        assertEquals(listOf(332f, 22f, 51f, 24f), listOf(frame.left, frame.top, frame.width, frame.height))
        assertEquals(PdfMargins(2.85f, 2.85f, 2.85f, 2.85f), frame.padding)
        assertEquals(PdfColor(233, 239, 208), frame.fill)
        assertEquals("txbxContent", frame.content.name.localPart)
        val saved = mixed.replace("""noChangeArrowheads="1"""", """noChangeArrowheads="1" noChangeShapeType="1"""")
            .replace("<a:extLst/>", """<a:extLst xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main">
               <a:ext uri="{AF507438-7753-43E0-B8FC-AC1667EBCBE1}"><a14:hiddenEffects><a:effectLst/></a14:hiddenEffects></a:ext>
               </a:extLst>""".trimIndent())
        val savedFrame = read(saved).frames.single().geometry
        assertEquals(frame.padding, savedFrame.padding)
        assertEquals(frame.fill, savedFrame.fill)
        assertThrows(IllegalArgumentException::class.java) {
            read(saved.replace("<a14:hiddenEffects><a:effectLst/>", "<a14:hiddenEffects><a:effectLst><a:outerShdw/></a:effectLst>"))
        }
        val overlap = box.replace("""x="124" y="24"""", """x="54" y="24"""")
        val boxAbove = read(xml.replace("</wpg:wgp>", overlap + "</wpg:wgp>"))
        val pictureAbove = read(xml.replace("<pic:pic>", overlap + "<pic:pic>"))
        assertTrue(boxAbove.pictures.single().memberIndex < boxAbove.frames.single().memberIndex)
        assertTrue(pictureAbove.pictures.single().memberIndex > pictureAbove.frames.single().memberIndex)
        for (invalid in listOf(
            mixed.replace("""x="124" y="24"""", """x="175" y="24""""),
            mixed.replace("noAutofit", "spAutoFit"),
            mixed.replace("E9EFD0", "bogus"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
    }

    @Test
    fun `full-width square wrapping reserves its bottom edge and unwrapped pictures reserve nothing`() {
        val lowered = xml.replace("254000", "1016000")
        fun fullWidth(markup: String) = markup.replace("2286000", "6096000")
        assertEquals(110f, read(fullWidth(lowered)).minimumBodyOffset)
        val effect = lowered.replace("<wp:wrapSquare", """<wp:effectExtent l="0" t="0" r="0" b="12700"/><wp:wrapSquare""")
        assertEquals(111f, read(fullWidth(effect)).minimumBodyOffset)
        val unwrapped = lowered.replace("""<wp:wrapSquare wrapText="bothSides"/>""", "<wp:wrapNone/>")
        assertEquals(0f, read(unwrapped).minimumBodyOffset)
        assertEquals(0f, read(lowered).minimumBodyOffset)
        assertEquals(110f, read(lowered).sideWrapBottom)
    }

    @Test
    fun `an existing occupied header can keep a narrow wrapping group away from the body`() {
        val wrapped = xml.replace("254000", "1016000").replace("<wpg:grpSpPr>", """<wpg:grpSpPr bwMode="auto">""")
        fun readBelow(offset: Float, markup: String = wrapped) =
            WordPageBandPictureGroup.read(parse(markup), { _, _ -> }, page, occupiedHeaderFloor = offset) { _, message ->
                throw IllegalArgumentException(message)
            }
        assertEquals(0f, readBelow(112f).sideWrapBottom)
        assertEquals(110f, readBelow(109f).sideWrapBottom)
        assertThrows(IllegalArgumentException::class.java) { readBelow(112f, wrapped.replace("auto", "gray")) }
    }

    @Test
    fun `header artwork must stay inside its viewport and the physical page`() {
        assertFalse(WordPageBandPictureGroup.matchesHeader(parse(xml.replace("</wpg:wgp>", "<wpg:grpSp/></wpg:wgp>"))))
        for (invalid in listOf(
            xml.replace("254000", "9144000"),
            xml.replace("bothSides", "left"),
            xml.replace("cx=\"80\"", "cx=\"181\""),
            xml.replace("center", "outside"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
    }
}
