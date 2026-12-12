package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfTextBox
import dev.nuaforma.pdf.PdfTextBoxAutoFit
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordFrameTextMetadataTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val fit = "<a:spAutoFit/>"
    private val warp = """<a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp>"""

    private fun read(body: String) = xml.read("""
        <root xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
          xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:other="urn:other">$body</root>
        """.trimIndent().toByteArray())

    private fun body(wrap: String = "square", attributes: String = "", children: String = fit) =
        """<wps:bodyPr rot="0" vert="horz" wrap="$wrap" $attributes>$children</wps:bodyPr>"""

    private fun reject(node: XmlElement, message: String): Nothing =
        throw IllegalArgumentException("${node.name.localPart}: $message")

    private fun validate(body: String, unrotated: Boolean = true) =
        WordFrameTextMetadata.validate(read(body).elements().single(), unrotated, ::reject)

    @Test
    fun `fixed frames accept recognized single column policy with an unwarped preset`() {
        val noAutofit = "<a:noAutofit/>"
        val settings = """numCol="1" spcCol="0" rtlCol="0" fromWordArt="0" forceAA="0" compatLnSpc="1"
            horzOverflow="overflow" vertOverflow="overflow" spcFirstLastPara="0""""
        fun fixed(source: String, unrotated: Boolean = true) =
            WordFrameTextMetadata.validateFixed(read(source).elements().single(), unrotated, ::reject)

        fixed(body(attributes = settings, children = warp + noAutofit))
        for (spacing in listOf("1", "true", "0", "false")) {
            fixed(body(attributes = "spcFirstLastPara=\"$spacing\"", children = noAutofit))
        }
        fixed(body(children = noAutofit), unrotated = false)
        assertThrows(IllegalArgumentException::class.java) {
            fixed(body(attributes = settings, children = warp + noAutofit), unrotated = false)
        }
        for (attribute in listOf("""numCol="2"""", """spcCol="66"""", """other:rtlCol="0"""",
            """horzOverflow="clip"""", """fromWordArt="1"""", """compatLnSpc="bad"""", """spcFirstLastPara="bad""""))
            assertThrows(IllegalArgumentException::class.java) { fixed(body(attributes = attribute, children = noAutofit)) }
        for (preset in listOf(warp.replace("textNoShape", "textWave1"), warp + warp,
            warp.replace("<a:avLst/>", "<other:avLst/>"), """<a:noAutofit val="0"/>"""))
            assertThrows(IllegalArgumentException::class.java) { fixed(body(children = preset + noAutofit)) }
    }

    @Test
    fun `a horizontal frame preserves its qualified autofit mode and optional unwarped preset`() {
        assertEquals(PdfTextBoxAutoFit.HEIGHT, validate(body()))
        assertEquals(PdfTextBoxAutoFit.WIDTH_AND_HEIGHT, validate(body("none", """upright="1" anchorCtr="0"
            numCol="1" vertOverflow="overflow" compatLnSpc="true"""", warp + fit)))
        assertNull(validate(body(children = "")))
        assertNull(validate(body(attributes = """upright="false"""", children = ""), unrotated = false))
        assertThrows(IllegalArgumentException::class.java) { validate(body(attributes = """spcFirstLastPara="1"""")) }
    }

    @Test
    fun `omitted autofit geometry uses horizontal text and square wrapping defaults`() {
        val omitted = "<wps:bodyPr>$fit</wps:bodyPr>"
        assertEquals(validate(body()), validate(omitted))
        assertEquals(PdfTextBoxAutoFit.WIDTH_AND_HEIGHT, validate("""<wps:bodyPr wrap="none">$fit</wps:bodyPr>"""))
        assertEquals("bodyPr: Shape autofit requires unrotated horizontal text",
            assertThrows(IllegalArgumentException::class.java) { validate(omitted, unrotated = false) }.message)
    }

    @Test
    fun `autofit rejects incompatible rotation wrapping and editing flags`() {
        val cases = listOf(
            body(attributes = """other:upright="0"""") to "Invalid original frame text flag namespace",
            body(attributes = """anchorCtr="true"""") to "Unsupported frame bodyPr/@anchorCtr",
            body(attributes = """upright="yes"""") to "Invalid original frame bodyPr/@upright",
            body().replace("rot=\"0\"", "rot=\"1\"") to "Shape autofit requires unrotated horizontal text",
            body().replace("vert=\"horz\"", "vert=\"vert\"") to "Shape autofit requires unrotated horizontal text",
            body("invalid") to "Unsupported shape autofit text wrapping",
        )
        for ((element, reason) in cases) assertEquals("bodyPr: $reason",
            assertThrows(IllegalArgumentException::class.java) { validate(element) }.message)
        assertEquals("bodyPr: Upright text in rotated frames is not qualified",
            assertThrows(IllegalArgumentException::class.java) { validate(body(attributes = """upright="true""""), false) }.message)
        assertEquals("bodyPr: Shape autofit requires unrotated horizontal text",
            assertThrows(IllegalArgumentException::class.java) { validate(body(), false) }.message)
    }

    @Test
    fun `autofit rejects malformed fit declarations and text policies at the responsible element`() {
        val cases = listOf(
            body(children = fit + fit) to "spAutoFit: Duplicate shape autofit declaration",
            body(children = "<other:spAutoFit/>") to "spAutoFit: Invalid original shape autofit namespace",
            body(attributes = """other:numCol="1"""") to "bodyPr: Unsupported original shape autofit text policy",
            body(attributes = """numCol="2"""") to "bodyPr: Unsupported original shape autofit text policy",
            body(children = "visible" + fit) to "bodyPr: Unsupported original shape autofit text policy",
            body(children = """<a:spAutoFit val="1"/>""") to "spAutoFit: Invalid shape autofit properties",
            body(children = "<a:spAutoFit><a:avLst/></a:spAutoFit>") to "spAutoFit: Invalid shape autofit properties",
            body(children = "<a:spAutoFit>visible</a:spAutoFit>") to "spAutoFit: Invalid shape autofit properties",
            body(children = fit + warp + warp) to "prstTxWarp: Multiple additional shape autofit properties",
        )
        for ((element, diagnostic) in cases) assertEquals(diagnostic,
            assertThrows(IllegalArgumentException::class.java) { validate(element) }.message)
    }

    @Test
    fun `autofit does not accept warped text or unqualified adjustment lists`() {
        for (preset in listOf(warp.replace("a:prstTxWarp", "other:prstTxWarp"), warp.replace("prstTxWarp", "other"),
            warp.replace("prst=", "other:prst="), warp.replace("textNoShape", "textWave1"),
            warp.replace("<a:avLst/>", "visible<a:avLst/>"))) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) { validate(body(children = fit + preset)) }
                .message!!.endsWith("Only an unwarped text preset is qualified for shape autofit"))
        }
        for (adjustments in listOf("", "<other:avLst/>", "<a:noFill/>", "<a:avLst/><a:avLst/>",
            "<a:avLst>visible</a:avLst>")) {
            assertEquals("prstTxWarp: Invalid unwarped autofit adjustment list", assertThrows(IllegalArgumentException::class.java) {
                validate(body(children = fit + warp.replace("<a:avLst/>", adjustments)))
            }.message)
        }
    }

    @Test
    fun `source validation selects only text frames and checks body properties and transform rotation`() {
        fun shape(body: String, transform: String = "") =
            "<wps:wsp><wps:spPr>$transform</wps:spPr><wps:txbx/>$body</wps:wsp>"
        fun source(shape: String) = WordFrameTextMetadata.validateSource(read(shape), context, ::reject)

        source("<wps:wsp/><wps:other/><other:wsp><wps:txbx/></other:wsp>" + shape(body()))
        source(shape(body(), "<a:xfrm/>"))
        source(shape(body(), """<a:xfrm rot="0"/>"""))
        for ((element, reason) in listOf(
            shape("") to "wsp: Missing or duplicate frame bodyPr",
            shape(body() + body()) to "bodyPr: Missing or duplicate frame bodyPr",
            shape(body(), """<a:xfrm rot="bad"/>""") to "xfrm: Invalid original frame xfrm/@rot",
            shape(body(), """<a:xfrm rot="21600001"/>""") to "xfrm: Invalid original frame xfrm/@rot",
            shape(body(), """<a:xfrm rot="-60000"/>""") to "bodyPr: Shape autofit requires unrotated horizontal text",
        )) assertEquals(reason, assertThrows(IllegalArgumentException::class.java) { source(element) }.message)
    }

    @Test
    fun `an unrotated fixed shape inherits horizontal top aligned text when geometry attributes are absent`() {
        val parts = PdfFixture.unzip(requireNotNull(javaClass.getResourceAsStream("/floating-drawings/control/a4/source.docx"))
            .use { it.readBytes() })
        val document = "word/document.xml"
        val original = parts.getValue(document).decodeToString()
        val node = requireNotNull(Regex("""<(?:[A-Za-z0-9]+:)?bodyPr\b[^>]*>""").find(original)).value
        fun read(value: String): PdfTextBox {
            val bytes = PdfFixture.zip(parts + (document to original.replaceFirst(node, value).toByteArray()))
            return NativeDocxReader(context) { _, _, _ -> "font" }.read(bytes, inspectImages = true)
                .blocks.filterIsInstance<PdfTextBox>().single()
        }

        val explicit = read(node)
        val omitted = node.replace(Regex("""\s(?:rot="0"|vert="horz"|anchor="t")"""), "")
        assertNotEquals(node, omitted)
        val implicit = read(omitted)
        assertEquals(explicit.rotation, implicit.rotation)
        assertEquals(explicit.verticalAlignment, implicit.verticalAlignment)
        assertEquals(explicit.padding, implicit.padding)
        assertThrows(NativeDocxReadException::class.java) { read(node.replace("""vert="horz"""", """vert="vert270"""")) }
    }
    @Test
    fun `fixed vertical labels keep their physical rectangle and rotate only their text layout`() {
        val drawing = """
            <w:drawing xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="1" behindDoc="0"
                locked="0" layoutInCell="1" allowOverlap="1">
                <wp:simplePos x="0" y="0"/>
                <wp:positionH relativeFrom="page"><wp:posOffset>914400</wp:posOffset></wp:positionH>
                <wp:positionV relativeFrom="paragraph"><wp:posOffset>254000</wp:posOffset></wp:positionV>
                <wp:extent cx="101600" cy="825500"/><wp:effectExtent l="0" t="0" r="0" b="0"/><wp:wrapNone/><wp:docPr id="1" name="Label"/>
                <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                  <wps:wsp><wps:cNvSpPr txBox="1"/><wps:spPr>
                    <a:xfrm><a:off x="0" y="0"/><a:ext cx="101600" cy="825500"/></a:xfrm>
                    <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/>
                  </wps:spPr>
                  <wps:txbx><w:txbxContent><w:p><w:pPr><w:spacing w:lineRule="exact" w:line="132"/></w:pPr>
                    <w:r><w:rPr><w:sz w:val="12"/></w:rPr><w:t>Vertical label</w:t></w:r>
                  </w:p></w:txbxContent></wps:txbx>
                  <wps:bodyPr vert="vert270" wrap="square" lIns="0" rIns="0" tIns="0" bIns="0" rtlCol="0">
                    <a:noAutofit/>
                  </wps:bodyPr></wps:wsp>
                </a:graphicData></a:graphic>
              </wp:anchor>
            </w:drawing>
        """.trimIndent()
        fun model(shape: String): PdfTextBox {
            val parts = PdfFixture.parts()
            val document = "word/document.xml"
            parts[document] = parts.getValue(document).decodeToString().replace("<w:body>",
                "<w:body><w:p><w:r><w:t>Before</w:t></w:r></w:p><w:p><w:r>$shape</w:r></w:p>").toByteArray()
            return NativeDocxReader(context) { _, _, _ -> "font" }.read(PdfFixture.zip(parts), inspectImages = true)
                .blocks.filterIsInstance<PdfTextBox>().single()
        }
        val rev = model(drawing)
        assertEquals(-90f, rev.rotation)
        assertEquals(65f, rev.width)
        assertEquals(8f, rev.height)
        assertEquals(76f, rev.left + rev.width / 2)
        assertEquals(52.5f, rev.top + rev.height / 2)
        assertNotNull(rev.anchorParagraphId)
        assertEquals(90f, model(drawing.replace("vert270", "vert")).rotation)
        assertThrows(NativeDocxReadException::class.java) {
            model(drawing.replace("<a:noFill/>", """<a:solidFill><a:srgbClr val="000000"/></a:solidFill>"""))
        }
        assertThrows(NativeDocxReadException::class.java) {
            model(drawing.replace("""lIns="0"""", """lIns="12700""""))
        }
    }

}
