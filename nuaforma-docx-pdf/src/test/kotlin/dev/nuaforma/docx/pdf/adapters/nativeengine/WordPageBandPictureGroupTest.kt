package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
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
            xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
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
    fun `header artwork must stay inside its viewport and above the body margin`() {
        assertFalse(WordPageBandPictureGroup.matchesHeader(parse(xml.replace("</wpg:wgp>", "<wpg:grpSp/></wpg:wgp>"))))
        for (invalid in listOf(
            xml.replace("254000", "1143000"),
            xml.replace("bothSides", "left"),
            xml.replace("cx=\"80\"", "cx=\"181\""),
            xml.replace("center", "outside"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
    }
}
