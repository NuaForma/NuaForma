package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordHeaderDrawingGroup
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordThemeColors
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextBox
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeHeaderParagraphFrameTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `inline header groups preserve child coordinates and reserve their scaled advance`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes(fixture)
        for (height in listOf(762_000, 889_000)) {
            val edited = group(source, height)
            val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(edited)
            val header = requireNotNull(document.flow?.header)
            val frame = header.blocks.filterIsInstance<PdfTextBox>().single()
            val host = header.blocks.filterIsInstance<PdfParagraph>().single()
            val rule = host.lines.single()
            assertEquals(2f, frame.left - document.page.margins.left, .001f)
            assertEquals(80f, frame.width, .001f)
            assertEquals(32f * height / 762_000f, frame.height, .001f)
            assertEquals(120f, rule.toX - rule.fromX, .001f)
            assertEquals(height / 12700f, rule.fromY - frame.top, .001f)
            assertEquals(PdfColor(246, 130, 32), rule.stroke.color)
            assertEquals(height / 12700f + .9f, requireNotNull(host.format.exactLineHeight), .001f)
            assertTrue(host.spaceAfter >= 6f)
            Loader.loadPDF(support.generate(edited, "standard")).use { pdf ->
                assertTrue(PDFTextStripper().getText(pdf).contains("GROUP TITLE"))
                val image = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                val pixel = java.awt.Color(image.getRGB((2 * (rule.fromX + 30)).toInt(), (2 * rule.fromY).toInt()))
                assertTrue(pixel.red > 200 && pixel.green in 90..175 && pixel.blue < 80)
            }
        }
    }

    @Test
    fun `an active group transform outside the qualified geometry is rejected`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = group(support.bytes(fixture), 762_000)
        val rotated = rewrite(source) { it.replace("<a:xfrm>", """<a:xfrm rot="600000">""") }
        assertThrows(GenerationException::class.java) { support.generate(rotated, "standard") }
    }

    private fun group(source: ByteArray, height: Int): ByteArray = rewrite(source) { groupXml(height) }

    private fun groupXml(height: Int): String =
        """
        <w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
               xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
               xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
               xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
               xmlns:wsp="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
               xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
          <w:p><w:r><mc:AlternateContent><mc:Choice Requires="wpg"><w:drawing><wp:inline>
           <wp:extent cx="1524000" cy="$height"/><wp:effectExtent l="0" t="0" r="0" b="11430"/>
           <wp:docPr id="1" name="Group"/><a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
           <wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1524000" cy="$height"/>
           <a:chOff x="0" y="0"/><a:chExt cx="1524000" cy="762000"/></a:xfrm></wpg:grpSpPr>
           <wsp:wsp><wsp:cNvSpPr txBox="1"/><wsp:spPr><a:xfrm><a:off x="25400" y="0"/><a:ext cx="1016000" cy="406400"/></a:xfrm>
           <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></wsp:spPr>
           <wsp:txbx><w:txbxContent><w:p><w:r><w:t>GROUP TITLE</w:t></w:r></w:p></w:txbxContent></wsp:txbx>
           <wsp:bodyPr lIns="0" tIns="0" rIns="0" bIns="0"/></wsp:wsp>
           <wsp:wsp><wsp:spPr><a:xfrm><a:off x="0" y="762000"/><a:ext cx="1524000" cy="0"/></a:xfrm>
           <a:prstGeom prst="line"/><a:ln w="19050"><a:solidFill><a:srgbClr val="F68220"/></a:solidFill></a:ln></wsp:spPr></wsp:wsp>
           </wpg:wgp></a:graphicData></a:graphic></wp:inline></w:drawing></mc:Choice><mc:Fallback/>
          </mc:AlternateContent></w:r></w:p>
        </w:hdr>
        """.trimIndent()

    private fun groupDrawing(xml: String): XmlElement =
        ConversionXml(GenerationContext()).read(xml.toByteArray()).descendants().single { it.name.localPart == "drawing" }

    private fun rejectGroup(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")

    @Test
    fun `grouped header geometry rejects active metadata coordinates and decorations`() {
        val source = groupXml(762_000)
        val variants = listOf(
            source.replace("<w:drawing>", """<w:drawing w:extra="1">"""),
            source.replace("<wp:inline>", """<wp:inline distR="12700">"""),
            source.replace("<wp:inline>", """<wp:inline w:extra="0">"""),
            source.replace("<wp:docPr ", "<wp:unknown/><wp:docPr "),
            source.replace("""name="Group"""", """active="Group""""),
            source.replace("<wp:docPr", """<wp:cNvGraphicFramePr cap="1"/><wp:docPr"""),
            source.replace("<wp:extent ", """<wp:extent z="5" """),
            source.replace("""cx="1524000"""", """cx="900000000""""),
            source.replace("""b="11430"""", """b="63500""""),
            source.replace("""t="0" r="0"""", """t="12700" r="0""""),
            source.replace("<wpg:wgp>", """<wpg:wgp active="1">"""),
            source.replace("<wpg:wgp>", """<wpg:wgp><wpg:cNvGrpSpPr active="1"/>"""),
            source.replace("</wpg:wgp>", "<wsp:bodyPr/></wpg:wgp>"),
            source.replace("<wpg:grpSpPr>", """<wpg:grpSpPr bwMode="gray">"""),
            source.replace("<a:chOff ", "<a:chExt/><a:chOff "),
            source.replace("""<a:chOff x="0" y="0"/>""", """<a:chOff x="12700" y="0"/>"""),
            source.replace("""<a:chExt cx="1524000" cy="762000"/>""", """<a:chExt cx="1524000" cy="0"/>"""),
            source.replace("""<a:chExt cx="1524000" cy="762000"/>""", """<a:chExt cx="1000000" cy="762000"/>"""),
            source.replace("""<a:off x="25400" y="0"/>""", """<a:off x="-25400" y="0"/>"""),
            source.replace("""<a:ext cx="1016000" cy="406400"/>""", """<a:ext cx="1016000" cy="0"/>"""),
            source.replace("""txBox="1"""", """txBox="0""""),
            source.replace("<w:txbxContent><w:p>", "<w:txbxContent><w:tbl/><w:p>"),
            source.replace("<w:txbxContent>", """<w:txbxContent w:mode="1">"""),
            source.replace("""lIns="0"""", """lIns="1000000""""),
            source.replace("<wsp:bodyPr ", """<wsp:bodyPr vert="vert" """),
            source.replace("</wsp:spPr>", "<a:effectLst/></wsp:spPr>"),
            source.replace("""<a:prstGeom prst="rect"/>""", """<a:prstGeom prst="rect"><a:avLst><a:gd/></a:avLst></a:prstGeom>"""),
            source.replace("""<a:off x="0" y="762000"/><a:ext cx="1524000" cy="0"/>""",
                """<a:off x="0" y="749300"/><a:ext cx="1524000" cy="12700"/>"""),
            source.replace("""<a:ln w="19050">""", """<a:ln w="19050" cap="round">"""),
        )
        val base = groupDrawing(source)
        assertTrue(WordHeaderDrawingGroup.matches(base))
        val group = WordHeaderDrawingGroup.read(base, WordThemeColors(null, ::rejectGroup), null, ::rejectGroup)
        assertEquals(120f, group.width)
        assertEquals(80f, group.frame?.width)
        for ((index, xml) in variants.withIndex()) {
            val drawing = groupDrawing(xml)
            assertThrows(IllegalStateException::class.java, {
                WordHeaderDrawingGroup.read(drawing, WordThemeColors(null, ::rejectGroup), null, ::rejectGroup)
            }, "invalid header group case $index")
        }
    }

    @Test
    fun `grouped header frames accept editing defaults without altering the stored geometry`() {
        val source = groupXml(762_000)
        fun read(xml: String): WordHeaderDrawingGroup.Group =
            WordHeaderDrawingGroup.read(groupDrawing(xml), WordThemeColors(null, ::rejectGroup), null, ::rejectGroup)
        val edited = source.replace("<wp:inline>", """<wp:inline distL="0"
            xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" wp14:anchorId="AB012345">""")
            .replace("<wp:docPr ", "<wp:cNvGraphicFramePr/><wp:docPr ")
            .replace("<wpg:wgp>", "<wpg:wgp><wpg:cNvGrpSpPr/>")
            .replace("""<wsp:cNvSpPr txBox="1"/>""", """<wsp:cNvPr name="Box"/><wsp:cNvSpPr txBox="true"/>""")
            .replace("""<a:prstGeom prst="rect"/>""", """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""")
            .replace("""<a:srgbClr val="FFFFFF"/></a:solidFill>""", """<a:srgbClr val="FFFFFF"/></a:solidFill><a:ln w="12700"><a:noFill/></a:ln>""")
            .replace("""<wsp:bodyPr lIns="0" tIns="0" rIns="0" bIns="0"/>""", """
                <wsp:bodyPr lIns="0" tIns="0" rIns="0" bIns="0" compatLnSpc="true" forceAA="false" vertOverflow="overflow">
                  <a:noAutofit/><a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp>
                </wsp:bodyPr>""".trimIndent())
        val baseline = read(source)
        val qualified = read(edited)
        assertEquals(baseline.width, qualified.width)
        assertEquals(baseline.height, qualified.height)
        assertEquals(baseline.effect, qualified.effect)
        assertEquals(baseline.rule, qualified.rule)
        assertEquals(baseline.frame?.padding, qualified.frame?.padding)
        assertTrue(requireNotNull(qualified.frame).visibleTextOverflow)
        for ((original, replacement) in listOf(
            """wp14:anchorId="AB012345"""" to """wp14:anchorId="INVALID"""",
            "wp14:anchorId=" to "wp14:unknown=",
            """<wsp:cNvPr name="Box"/>""" to """<wsp:cNvPr unexpected="Box"/>""",
            "<wpg:cNvGrpSpPr/>" to "<wpg:cNvGrpSpPr><a:extra/></wpg:cNvGrpSpPr>",
            """<a:noAutofit/>""" to """<a:noAutofit mode="1"/>""",
            """prst="textNoShape"""" to """prst="textArchUp"""",
            """<a:prstTxWarp prst="textNoShape"><a:avLst/>""" to """<a:prstTxWarp prst="textNoShape"><a:avLst><a:gd/></a:avLst>""",
            """<a:ln w="12700"><a:noFill/></a:ln>""" to """<a:ln w="12700" cmpd="dbl"><a:noFill/></a:ln>""",
            """<a:ln w="12700"><a:noFill/></a:ln>""" to """<a:ln w="12700"><a:noFill><a:extra/></a:noFill></a:ln>""",
        )) {
            val malformed = edited.replaceFirst(original, replacement)
            assertTrue(malformed != edited, replacement)
            assertThrows(IllegalStateException::class.java, { read(malformed) }, replacement)
        }
    }

    @Test
    fun `the first header frame uses the header origin before paragraph spacing`() {
        val support = NativeWordFeatureSupport(temporary)
        val relative = support.bytes(fixture)
        val absolute = rewrite(relative) { header ->
            header.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
        }
        assertSamePage(support, relative, absolute)
    }

    @Test
    fun `a later fixed header frame uses its unprinted paragraph origin`() {
        val support = NativeWordFeatureSupport(temporary)
        val prefix = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr></w:p>"""
        val later = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "").replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val absolute = rewrite(later) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>482600""")
        }
        assertSamePage(support, later, absolute)

        val withVisibleHost = rewrite(support.bytes(fixture)) {
            it.replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(withVisibleHost, "standard", output)
        }
        assertEquals(0, output.size())
        val diagnostic = failure.diagnostics.single()
        assertEquals(part, diagnostic.part)
        assertTrue(diagnostic.sourceContext?.path.orEmpty().contains("positionV"))
    }

    @Test
    fun `an isolated fixed page frame can carry the saved no-overlap flag`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
        }
        val noOverlap = rewrite(absolute) { it.replace("""allowOverlap="1"""", """allowOverlap="0"""") }
        assertSamePage(support, noOverlap, absolute)
        val nonIsolated = rewrite(noOverlap) { it.replaceFirst("<w:p>", "<w:p/><w:p>") }
        assertThrows(GenerationException::class.java) { support.generate(nonIsolated, "standard") }
    }

    @Test
    fun `an isolated header frame resolves its margin width and page height percentages`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
                .replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                    """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<wp:posOffset>3175000", "<wp:posOffset>720090")
                .replace("""cx="2286000" cy="508000"""", """cx="6120130" cy="320764"""")
        }
        val relative = rewrite(absolute) {
            val sizing = """<wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>100000</wp14:pctWidth></wp14:sizeRelH>
                <wp14:sizeRelV relativeFrom="page"><wp14:pctHeight>3000</wp14:pctHeight></wp14:sizeRelV>"""
            it.replace("""<wp:positionH relativeFrom="page"><wp:posOffset>720090</wp:posOffset>""",
                """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align>""")
                .replace("</wp:anchor>", "$sizing</wp:anchor>")
        }
        // The fixed reference rounds the percentage-derived height to a whole EMU.
        assertSamePage(support, relative, absolute, pixelDrift = .001)
    }

    private fun assertSamePage(support: NativeWordFeatureSupport, source: ByteArray, reference: ByteArray, pixelDrift: Double = 0.0) {
        Loader.loadPDF(support.generate(source, "standard")).use { actual ->
            Loader.loadPDF(support.generate(reference, "standard")).use { expected ->
                assertEquals(1, actual.numberOfPages)
                assertEquals(1, expected.numberOfPages)
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = pixelDrift
                    threshold = 1
                }
            }
        }
    }

    private fun rewrite(source: ByteArray, change: (String) -> String): ByteArray {
        val parts = PdfFixture.unzip(source).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        val changed = change(original)
        check(changed != original)
        parts[part] = changed.toByteArray()
        return PdfFixture.zip(parts)
    }

    private companion object {
        const val fixture = "/header-paragraph-frame/a4-relative.docx"
        const val part = "word/header7.xml"
    }
}
