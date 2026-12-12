package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordClosedFillPathTest {
    private val point = """<a:pt x="250" y="500"/>"""
    private val closing = "<a:close/>"
    private val move = """<a:moveTo><a:pt x="0" y="0"/></a:moveTo>"""
    private val line = "<a:lnTo>$point</a:lnTo>"
    private val curve = """<a:cubicBezTo><a:pt x="500" y="750"/><a:pt x="750" y="1000"/><a:pt x="1000" y="0"/></a:cubicBezTo>"""
    private val path = """<a:path w="1000" h="1000">$move$line$curve$closing</a:path>"""
    private val body = """
        <a:avLst/><a:gdLst><a:gd name="connsiteX1" fmla="*/ 9 w 1000"/></a:gdLst>
        <a:ahLst/><a:cxnLst><a:cxn ang="0"><a:pos x="connsiteX1" y="connsiteY1"/></a:cxn></a:cxnLst>
        <a:rect l="l" t="t" r="r" b="b"/><a:pathLst>$path</a:pathLst>
    """.trimIndent()

    private fun read(body: String = this.body, width: Float = 100f, height: Float = 200f,
        halfTurn: Boolean = false, roundedExtent: Boolean = false) =
        WordClosedFillPath.read(ConversionXml(GenerationContext()).read(
            """<a:custGeom xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:o="urn:other">$body</a:custGeom>""".toByteArray()),
            width, height, halfTurn, ::reject, roundedExtent)

    private fun reject(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")

    @Test
    fun `closed paths scale lines and curves and apply a half-turn without using saved guides`() {
        val normal = read()
        assertEquals(PdfPathPoint(0f, 0f), normal.start)
        assertEquals(listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(25f, 100f)),
            PdfFillPathSegment.CubicTo(PdfPathPoint(50f, 150f), PdfPathPoint(75f, 200f), PdfPathPoint(100f, 0f)),
        ), normal.segments)
        val turned = read(halfTurn = true)
        assertEquals(PdfPathPoint(100f, 200f), turned.start)
        assertEquals(PdfFillPathSegment.LineTo(PdfPathPoint(75f, 100f)), turned.segments.first())
    }

    @Test
    fun `opaque page header artwork preserves its filled path within the physical page`() {
        val xml = ConversionXml(GenerationContext())
        val part = """
            <wps:wsp xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <wps:cNvSpPr><a:spLocks/></wps:cNvSpPr><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="1143000" cy="698500"/></a:xfrm>
                <a:custGeom>$body</a:custGeom><a:solidFill><a:srgbClr val="C63381"/></a:solidFill>
              </wps:spPr><wps:bodyPr wrap="square" lIns="0" rIns="0" tIns="0" bIns="0" rtlCol="0">
                <a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>
              </wps:bodyPr>
            </wps:wsp>
        """.trimIndent()
        val extent = xml.read("""<extent cx="1143000" cy="698500"/>""".toByteArray())
        val page = PdfPage(595f, 842f, PdfMargins(72f, 72f, 72f, 72f))
        val order = PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, 9L)

        fun art(source: String = part, top: Float = 30f): PdfTextBox =
            WordClosedFillPath.pageBandArtwork(xml.read(source.toByteArray()), extent, 68f, top, page, order,
                PdfTextStyle("regular", 10f), WordThemeColors(null, ::reject), ::reject)

        val box = art()
        assertEquals(PdfBoxAnchor.PAGE, box.anchor)
        assertEquals(listOf(68f, 30f, 90f, 55f), listOf(box.left, box.top, box.width, box.height))
        assertEquals(order, box.drawingOrder)
        assertEquals(PdfColor(198, 51, 129), box.fill)
        assertEquals(read(width = 90f, height = 55f), box.backgroundPath)
        assertThrows(IllegalStateException::class.java) { art(top = 800f) }
        assertThrows(IllegalStateException::class.java) { art(part.replace("<a:spLocks/>", """<a:spLocks lockShape="1"/>""")) }
        assertThrows(IllegalStateException::class.java) { art(part.replace("</wps:spPr>", "<a:ln/></wps:spPr>")) }
    }

    @Test
    fun `one rounded coordinate is clamped only when the view box has corresponding precision`() {
        val rounded = body.replace("""x="1000" y="0"""", """x="1001" y="0"""")
        val expected = read(width = 1f)
        assertEquals(expected.segments, read(rounded, width = 1f, roundedExtent = true).segments)
        assertThrows(IllegalStateException::class.java) { read(rounded, width = 1f) }
        assertThrows(IllegalStateException::class.java) { read(rounded, width = 2f, roundedExtent = true) }
        assertThrows(IllegalStateException::class.java) { read(rounded.replace("1001", "1002"), width = 1f, roundedExtent = true) }
    }

    @Test
    fun `active or malformed geometry is rejected at the shape member that could change the visible path`() {
        val invalid = listOf(
            "<a:avLst/>$body",
            "<o:pathLst/>$body",
            "<a:unsupported/>$body",
            "text$body",
            body.replace("<a:avLst/>", "<a:avLst><a:gd/></a:avLst>"),
            body.replace("<a:ahLst/>", """<a:ahLst unknown="1"/>"""),
            body.replace("<a:gdLst>", """<a:gdLst unknown="1">"""),
            body.replace("<a:gdLst>", "<a:gdLst>" + """<a:gd name="connsiteX1" fmla="*/ 9 w 1000"/>""".repeat(64)),
            body.replace("<a:gd ", "<o:gd "),
            body.replace("connsiteX1", "guideX"),
            body.replace("*/ 9 w 1000", "val 88"),
            body.replace("<a:cxnLst>", """<a:cxnLst unknown="1">"""),
            body.replace("""ang="0"""", """ang="2700000""""),
            body.replace("<a:pos ", "<o:pos "),
            body.replace(""" y="connsiteY1"""", ""),
            body.replace("""y="connsiteY1"""", """y="900""""),
            body.replace("""b="b"""", """b="1000""""),
            body.replace("<a:pathLst>", """<a:pathLst width="1000">"""),
            body.replace(path, path + path),
            body.replace("""w="1000"""", """w="0""""),
            body.replace("""h="1000"""", """h="wide""""),
            body.replace(path, path.replace("<a:path ", """<a:path stroke="false" """)),
            body.replace(move, line),
            body.replace(line, ""),
            body.replace(closing, line),
            body.replace(closing, "<a:close>tail</a:close>"),
            body.replace("<a:moveTo>", """<a:moveTo mode="1">"""),
            body.replace("</a:moveTo>", "$point</a:moveTo>"),
            body.replace(line, "<a:lnTo>$point$point</a:lnTo>"),
            body.replace(curve, "<a:cubicBezTo>$point</a:cubicBezTo>"),
            body.replace(line, """<a:lnTo mode="1">$point</a:lnTo>"""),
            body.replace("<a:cubicBezTo>", """<a:cubicBezTo mode="1">"""),
            body.replace(point, """<o:pt x="250" y="500"/>"""),
            body.replace(point, """<a:pt x="250" y="500"><a:child/></a:pt>"""),
            body.replace(point, """<a:pt x="250" y="-1"/>"""),
        )
        for ((index, malformed) in invalid.withIndex()) {
            assertThrows(IllegalStateException::class.java, { read(malformed) }, "invalid geometry case $index")
        }
    }
}
