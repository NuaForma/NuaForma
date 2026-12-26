package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordFilledShapeGroup
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordThemeColors
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import javax.imageio.ImageIO

class NativePageBandInlineObjectsTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `grouped header lines share coordinates and retain paint order at their crossing`() {
        val placement = "position:absolute;mso-position-horizontal-relative:page;mso-position-vertical-relative:page;z-index:-1"
        val flat = """<v:line style="$placement" from="15pt,25pt" to="105pt,65pt" strokeweight="1.5pt" strokecolor="#204060"/>
            </w:pict></w:r><w:r><w:pict><v:line style="$placement" from="15pt,45pt" to="105pt,45pt" strokeweight="1.5pt" strokecolor="#CA5624"/>"""
        val group = """<v:group coordorigin="-100,200" coordsize="2000,500"
            style="$placement;margin-left:10pt;margin-top:20pt;width:100pt;height:50pt">
            <v:line style="position:absolute" from="0,250" to="1800,650" strokeweight="1.5pt" strokecolor="#204060"/>
            <v:line style="position:absolute" from="0,450" to="1800,450" strokeweight="1.5pt" strokecolor="#CA5624"/>
            </v:group>"""
        val support = NativeWordFeatureSupport(temporary)

        fun render(drawing: String, profile: String): BufferedImage {
            val header = """<w:p xmlns:v="urn:schemas-microsoft-com:vml"><w:r><w:pict>$drawing</w:pict></w:r></w:p>"""
            return Loader.loadPDF(support.generate(source(header = header), profile)).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            }
        }

        val expected = render(flat, "standard")
        assertEquals(Color(0xCA, 0x56, 0x24).rgb, expected.getRGB(120, 90))
        val origin = findInk(expected) { it.blue > it.green && it.green > it.red && it.red < 120 }
        assertEquals(15f, origin.first / 2f, 1f)
        assertEquals(25f, origin.second / 2f, 1f)
        for (profile in listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b")) {
            assertImagesMatch(expected, render(group, profile), profile) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
    }

    @Test
    fun `grouped footer pictures preserve scaling crop and stacking`() {
        val group = WordFilledShapeGroup.namespace
        val pictureTag = picture.substringAfter("uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
            .substringBefore("</a:graphicData>")
        val blue = pictureTag.replace("<a:stretch>", """<a:srcRect l="20000"/><a:stretch>""")
        val green = pictureTag.replace("r:embed=\"logo\"", "r:embed=\"secondLogo\"")
            .replace("id=\"1\"", "id=\"2\"").replace("x=\"0\" y=\"0\"", "x=\"609600\" y=\"152400\"")
        val footer = """
            <w:p xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:wpg="$group"><w:r>
            <mc:AlternateContent><mc:Choice Requires="wpg"><w:drawing>
            <wp:anchor simplePos="0" relativeHeight="10" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>254000</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>12700</wp:posOffset></wp:positionV>
            <wp:extent cx="914400" cy="381000"/><wp:wrapNone/><wp:docPr id="5" name="Logos"/>
            <a:graphic><a:graphicData uri="$group"><wpg:wgp><wpg:grpSpPr><a:xfrm>
            <a:off x="0" y="0"/><a:ext cx="914400" cy="381000"/><a:chOff x="0" y="0"/><a:chExt cx="1828800" cy="762000"/>
            </a:xfrm></wpg:grpSpPr>$blue$green</wpg:wgp></a:graphicData></a:graphic>
            </wp:anchor></w:drawing></mc:Choice><mc:Fallback/></mc:AlternateContent></w:r></w:p><w:p/>
        """.trimIndent()
        val support = NativeWordFeatureSupport(temporary)
        fun render(profile: String): BufferedImage =
            Loader.loadPDF(support.generate(source(footer = footer, footerPictures = true), profile)).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            }

        val standard = render("standard")
        val blueInk = findInk(standard) { it.blue > 200 && it.red < 40 }
        val greenInk = findInk(standard) { it.green > 200 && it.blue < 40 }
        assertEquals(92f, blueInk.first / 2f, .5f)
        assertEquals(24f, (greenInk.first - blueInk.first) / 2f, .5f)
        assertEquals(6f, (greenInk.second - blueInk.second) / 2f, .5f)
        assertEquals(Color.GREEN.rgb, standard.getRGB(greenInk.first + 10, greenInk.second + 8))
        assertImagesMatch(standard, render("pdfa-3b")) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        val rotated = footer.replace("<a:xfrm>", """<a:xfrm rot="60000">""")
        assertThrows(GenerationException::class.java) {
            support.generate(source(footer = rotated, footerPictures = true), "standard")
        }
    }

    @Test
    fun `a footer rule shares the page number baseline or moves one line above it`() {
        val support = NativeWordFeatureSupport(temporary)
        val field = """<w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple>"""
        fun observe(width: Int): Pair<NativeWordFeatureSupport.Position, Pair<Int, Int>?> {
            val footer = """<w:p><w:pPr><w:jc w:val="right"/></w:pPr>${if (width > 0) rule(width) else ""}$field</w:p>"""
            val rendered = try { support.generate(source(footer = footer), "standard") }
            catch (error: GenerationException) { throw AssertionError("Footer rule $width: ${error.diagnostics}", error) }
            Loader.loadPDF(rendered).use { pdf ->
                val marker = support.positions(pdf, Regex("1")).getValue("1")
                if (width == 0) return marker to null
                val raster = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                return marker to findInk(raster) { it.red > 200 && it.green in 95..170 && it.blue < 60 }
            }
        }
        val (baseline, _) = observe(0)
        val (besideMarker, shortRule) = observe(160)
        val (beneathRule, longRule) = observe(485)
        assertEquals(baseline, besideMarker)
        assertEquals(baseline, beneathRule)
        assertEquals(baseline.y, requireNotNull(shortRule).second / 2f, 1f)
        assertEquals(72f, requireNotNull(longRule).first / 2f, .5f)
        assertTrue(longRule.second / 2f in baseline.y - 15f..baseline.y - 8f)
        val rotated = rule(160).replace("<a:xfrm>", """<a:xfrm rot="60000">""")
        assertThrows(GenerationException::class.java) { support.generate(source(footer = "<w:p>$rotated$field</w:p>"), "standard") }
    }

    @Test
    fun `an inline header logo follows its saved right tab`() {
        val support = NativeWordFeatureSupport(temporary)
        fun observe(stop: Int): Pair<Int, Int> {
            val header = """<w:p><w:pPr><w:tabs><w:tab w:val="center" w:pos="3500"/><w:tab w:val="right" w:pos="$stop"/></w:tabs></w:pPr>
                <w:r><w:t xml:space="preserve"> </w:t></w:r><w:r><w:tab/></w:r><w:r><w:tab/></w:r>$picture</w:p>"""
            Loader.loadPDF(support.generate(source(header = header), "standard")).use { pdf ->
                return findInk(PDFRenderer(pdf).renderImageWithDPI(0, 144f)) { it.blue > 200 && it.red < 30 }
            }
        }
        val first = observe(8800)
        val second = observe(8400)
        assertEquals(72f + 440f - 96f, first.first / 2f, .5f)
        assertEquals(20f, (first.first - second.first) / 2f, .5f)
        assertEquals(18f, first.second / 2f, .5f)
        assertEquals(first.second, second.second)
    }

    @Test
    fun `a trailing unpainted space does not move the single inline logo in a footer table`() {
        val support = NativeWordFeatureSupport(temporary)
        val space = """<w:r><w:t xml:space="preserve"> </w:t></w:r>"""
        val logo = picture.replace("""cy="609600"""", """cy="304800"""")
        fun footer(trailing: String) = footerTable("""
            <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/><w:jc w:val="left"/></w:pPr>
                $logo$trailing</w:p>
        """.trimIndent())
        for (profile in listOf("standard", "pdfa-3b")) {
            fun render(trailing: String): BufferedImage =
                Loader.loadPDF(support.generate(source(footer = footer(trailing), footerPictures = true), profile)).use { pdf ->
                    assertEquals(1, pdf.numberOfPages)
                    PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                }
            assertImagesMatch(render(""), render(space), "Inline logo in a footer table") {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
        assertThrows(GenerationException::class.java) {
            support.generate(source(footer = footer(space.replace("> <", ">Visible<")), footerPictures = true), "standard")
        }
    }

    @Test
    fun `a page gallery in a footer table preserves the live page number`() {
        val support = NativeWordFeatureSupport(temporary)
        val paragraph = """
            <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/><w:jc w:val="right"/></w:pPr>
              <w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r>
              <w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>9</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>
            </w:p>
        """.trimIndent()
        val gallery = """
            <w:sdt><w:sdtPr><w:rPr><w:color w:val="7030A0"/></w:rPr><w:id w:val="5"/><w:docPartObj>
              <w:docPartGallery w:val="Page Numbers (Bottom of Page)"/><w:docPartUnique/>
            </w:docPartObj></w:sdtPr><w:sdtEndPr/><w:sdtContent>$paragraph</w:sdtContent></w:sdt>
        """.trimIndent()
        for (profile in listOf("standard", "pdfa-3b")) {
            fun render(content: String): BufferedImage =
                Loader.loadPDF(support.generate(source(footer = footerTable(content)), profile)).use { pdf ->
                    val text = PDFTextStripper().getText(pdf).lineSequence().map(String::trim).toList()
                    assertTrue("1" in text)
                    assertFalse("9" in text)
                    PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                }
            assertImagesMatch(render(paragraph), render(gallery), "Live page gallery in a footer table") {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
    }

    private fun footerTable(content: String) = """
        <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4800"/><w:tblLayout w:type="fixed"/>
          <w:tblCellMar><w:top w:type="dxa" w:w="0"/><w:left w:type="dxa" w:w="108"/>
            <w:bottom w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar>
        </w:tblPr><w:tblGrid><w:gridCol w:w="4800"/></w:tblGrid>
          <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4800"/></w:tcPr>$content</w:tc></w:tr>
        </w:tbl><w:p/>
    """.trimIndent()

    @Test
    fun `grouped footer artwork keeps its curved fill, painted text and physical right clip`() {
        val support = NativeWordFeatureSupport(temporary)
        val field = """<w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple>"""
        val footer = """<w:p>$group$field</w:p><w:p/>"""
        for (profile in listOf("standard", "pdfa-1b", "pdfa-3b")) {
            Loader.loadPDF(support.generate(source(footer = footer), profile)).use { pdf ->
                val labels = support.positions(pdf, Regex("FOOTER|ART|1"))
                assertTrue(labels.keys.containsAll(listOf("FOOTER", "ART", "1")))
                val image = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                val painted = Color(image.getRGB(image.width - 3, (labels.getValue("FOOTER").y * 2f - 18f).toInt()))
                assertTrue(painted.red in 55..75 && painted.green in 35..50 && painted.blue in 78..95)
            }
        }
        val invalid = footer.replace("rot=\"10800000\"", "rot=\"5400000\"")
        assertThrows(GenerationException::class.java) { support.generate(source(footer = invalid), "standard") }
    }

    @Test
    fun `grouped body artwork keeps its paragraph anchor and moves following text only when wrapped`() {
        val support = NativeWordFeatureSupport(temporary)
        val frame = group.replace("""relativeFrom="column"""", """relativeFrom="page"""")
            .replace(">4318000</wp:posOffset>", ">914400</wp:posOffset>").replace("FOOTER ART", "ARTWORK")
        fun template(drawing: String): ByteArray {
            val parts = PdfFixture.parts()
            parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
                .replace("DejaVu Sans", "Liberation Sans").toByteArray()
            parts["word/document.xml"] = """<w:document $namespaces><w:body>
                <w:p><w:r><w:t>BEFORE</w:t></w:r></w:p><w:p>$drawing</w:p>
                <w:p><w:r><w:t>AFTER</w:t></w:r></w:p>
                <w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440"
                    w:bottom="1440" w:left="1440" w:header="720" w:footer="720" w:gutter="0"/></w:sectPr>
                </w:body></w:document>""".toByteArray()
            return PdfFixture.zip(parts)
        }
        fun positions(drawing: String) = Loader.loadPDF(support.generate(template(drawing), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            support.positions(pdf, Regex("BEFORE|ARTWORK|AFTER"))
        }

        val fixed = positions(frame)
        val wrapped = positions(frame.replace("<wp:wrapNone/>", "<wp:wrapTopAndBottom/>"))
        assertEquals(fixed.getValue("BEFORE").y, wrapped.getValue("BEFORE").y, .01f)
        assertEquals(fixed.getValue("ARTWORK").y, wrapped.getValue("ARTWORK").y, .01f)
        assertTrue(wrapped.getValue("AFTER").y > fixed.getValue("AFTER").y + 10f)
    }

    @Test
    fun `footer source inspection rejects active geometry and formatting that cannot preserve located artwork`() {
        val field = """<w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple>"""
        fun inspect(footer: String) = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(source(footer = footer), inspectImages = true)

        val footer = """<w:p>$group$field</w:p><w:p/>"""
        val invalidGroups = listOf(
            """relativeFrom="column"""" to """relativeFrom="margin"""",
            """relativeFrom="paragraph"""" to """relativeFrom="page"""",
            """simplePos="0"""" to """simplePos="1"""",
            """locked="0"""" to """locked="1"""",
            """allowOverlap="1"""" to """allowOverlap="0"""",
            "<wp:wrapNone/>" to "<wp:wrapSquare/>",
            ">4318000</wp:posOffset>" to ">bogus</wp:posOffset>",
            ">25400</wp:posOffset>" to ">12700001</wp:posOffset>",
            """name="Footer artwork"""" to """unexpected="Footer artwork"""",
            """<a:chOff x="0" y="0"/>""" to """<a:chOff x="12700" y="0"/>""",
            """<a:chExt cx="2667000" cy="381000"/>""" to """<a:chExt cx="0" cy="381000"/>""",
            """prst="rect"""" to """prst="ellipse"""",
            "<wps:txbx>" to """<wps:txbx active="1">""",
            "<w:txbxContent>" to "<w:txbxContent><w:tbl/>",
            "<wps:bodyPr/>" to """<wps:bodyPr vert="vert"/>""",
            """<a:ln><a:noFill/></a:ln>""" to """<a:ln><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln>""",
        )
        inspect(footer)
        for ((original, replacement) in invalidGroups) {
            val modified = footer.replaceFirst(original, replacement)
            assertTrue(modified != footer, replacement)
            val failure = assertThrows(NativeDocxReadException::class.java, { inspect(modified) }, replacement)
            assertEquals("word/footer1.xml", failure.part)
        }

        val rule = rule(160)
        val invalidParagraphs = listOf(
            "<w:p>$rule</w:p>",
            "<w:p>$field$rule</w:p>",
            "<w:p>$rule$field<w:r><w:t>Unexpected</w:t></w:r></w:p>",
            """<w:p><w:pPr><w:jc w:val="center"/></w:pPr>$rule$field</w:p>""",
            """<w:p><w:pPr><w:ind w:left="240"/></w:pPr>$rule$field</w:p>""",
            """<w:p><w:pPr><w:ind w:right="240"/></w:pPr>$rule$field</w:p>""",
            """<w:p><w:pPr><w:ind w:firstLine="240"/></w:pPr>$rule$field</w:p>""",
        )
        for (invalid in invalidParagraphs) {
            val failure = assertThrows(NativeDocxReadException::class.java) { inspect(invalid) }
            assertEquals("word/footer1.xml", failure.part)
        }
    }

    @Test
    fun `grouped footer artwork preserves optional editing metadata and inset-only text layout`() {
        fun drawing(source: String) = ConversionXml(GenerationContext()).read("<w:root $namespaces>$source</w:root>".toByteArray())
            .descendants().single { it.name.localPart == "drawing" }
        fun reject(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")
        fun read(source: String) = WordFilledShapeGroup.read(drawing(source), WordThemeColors(null, ::reject), reject = ::reject)

        assertTrue(WordFilledShapeGroup.matches(drawing(group)))
        val optional = group.replace("<wp:wrapNone/>", """
            <wp:effectExtent l="0" t="0" r="12700" b="0"/><wp:wrapNone/><wp:cNvGraphicFramePr/>
        """.trimIndent()).replace("<wpg:wgp>", "<wpg:wgp><wpg:cNvGrpSpPr/>")
            .replace("<wps:cNvSpPr/>", """<wps:cNvPr name="Background"/><wps:cNvSpPr/>""")
            .replace("""<wps:cNvSpPr txBox="1"/>""", """<wps:cNvPr name="Label"/><wps:cNvSpPr txBox="true"/>""")
            .replace("""<a:prstGeom prst="rect"/>""", """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""")
            .replace("""</a:lnRef></wps:style>""", """
                </a:lnRef><a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>
                <a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef></wps:style>
            """.trimIndent())
        val base = read(group)
        val qualified = read(optional)
        assertEquals(base.width, qualified.width)
        assertEquals(base.height, qualified.height)
        assertEquals(base.left, qualified.left)
        assertEquals(base.top, qualified.top)
        assertFalse(WordFilledShapeGroup.matches(drawing(group.replace("custGeom", "prstGeom"))))
        assertFalse(WordFilledShapeGroup.matches(drawing(group.replace("wps:txbx>", "wps:other>"))))
        val insetStyle = """<wps:bodyPr rot="0" vert="horz" anchor="t" wrap="square"
            lIns="12700" tIns="25400" rIns="38100" bIns="50800"><a:noAutofit/></wps:bodyPr>"""
        val explicitInsets = optional.replace("<wps:bodyPr/></wps:wsp></wpg:wgp>", "$insetStyle</wps:wsp></wpg:wgp>")
        val inset = read(explicitInsets).text.padding
        assertEquals(1f, inset.left)
        assertEquals(2f, inset.top)
        assertEquals(3f, inset.right)
        assertEquals(4f, inset.bottom)
        for (invalidStyle in listOf(
            insetStyle.replace("""lIns="12700"""", """lIns="254001""""),
            insetStyle.replace("""tIns="25400"""", """tIns="not-a-number""""),
            insetStyle.replace("""wrap="square"""", """wrap="none""""),
            insetStyle.replace("""anchor="t"""", """anchor="ctr""""),
        )) {
            assertThrows(IllegalStateException::class.java) { read(explicitInsets.replace(insetStyle, invalidStyle)) }
        }

        for ((original, replacement) in listOf(
            """relativeFrom="column"""" to """relativeFrom="margin"""",
            "<wp:posOffset>" to """<wp:posOffset active="1">""",
            "4318000</wp:posOffset>" to "invalid</wp:posOffset>",
            "4318000</wp:posOffset>" to "12700001</wp:posOffset>",
            "4318000</wp:posOffset>" to "4318000<wp:unexpected/></wp:posOffset>",
            """<wp:extent cx="2667000" cy="381000"/>""" to """<wp:extent cx="12699" cy="381000"/>""",
            """<wp:extent cx="2667000" cy="381000"/>""" to """<wp:extent cx="12700001" cy="381000"/>""",
            """<wp:extent cx="2667000" cy="381000"/>""" to """<wp:extent cx="2667000" cy="12699"/>""",
            """<wp:extent cx="2667000" cy="381000"/>""" to """<wp:extent cx="2667000" cy="1524001"/>""",
            """<a:chExt cx="2667000" cy="381000"/>""" to """<a:chExt cx="0" cy="381000"/>""",
            """<a:chExt cx="2667000" cy="381000"/>""" to """<a:chExt cx="2667000" cy="0"/>""",
            """<a:chOff x="0" y="0"/>""" to """<a:chOff x="1" y="0"/>""",
            """<a:chOff x="0" y="0"/>""" to """<a:chOff x="0" y="-12700001"/>""",
            """<a:chOff x="0" y="0"/>""" to """<a:chOff x="unknown" y="0"/>""",
            """layoutInCell="1"""" to """layoutInCell="0"""",
            """<wp:simplePos x="0" y="0"/>""" to """<wp:simplePos x="1" y="0"/>""",
            """r="12700" b="0"""" to """r="12701" b="0"""",
            "<wp:cNvGraphicFramePr/>" to """<wp:cNvGraphicFramePr id="1"/>""",
            "<wpg:cNvGrpSpPr/>" to """<wpg:cNvGrpSpPr id="1"/>""",
            """<wps:cNvPr name="Label"/>""" to """<wps:cNvPr active="1"/>""",
            """<wps:cNvSpPr txBox="true"/>""" to """<wps:cNvSpPr txBox="false"/>""",
            """idx="minor"""" to """idx="major"""",
            """val="lt1"""" to """val="dk1"""",
            """<a:schemeClr val="lt1"/>""" to """<a:schemeClr val="lt1"><a:shade val="50000"/></a:schemeClr>""",
            """<a:shade val="50000"/>""" to """<a:tint val="50000"/>""",
            """<a:shade val="50000"/>""" to """<a:shade val="50000"/><a:tint val="50000"/>""",
            """<a:shade val="50000"/>""" to """<a:shade val="60000"/>""",
            """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""" to """<a:prstGeom prst="rect"><a:gd/></a:prstGeom>""",
            """<a:xfrm rot="10800000">""" to """<a:xfrm rot="0" flipH="1">""",
            """<a:xfrm rot="10800000">""" to """<a:xfrm rot="0"><a:off x="0" y="0"/>""",
            """x="254000" y="0"""" to """x="-1" y="0"""",
            """x="254000" y="0"""" to """x="254000" y="-1"""",
            """cx="2286000" cy="381000"""" to """cx="0" cy="381000"""",
            """cx="2286000" cy="381000"""" to """cx="2286000" cy="0"""",
            """cx="2286000" cy="381000"""" to """cx="3000000" cy="381000"""",
            """cx="2286000" cy="381000"""" to """cx="2286000" cy="420000"""",
            "<wps:txbx>" to """<wps:txbx flags="1">""",
            "<w:txbxContent>" to """<w:txbxContent w:mode="1">""",
            "</w:txbxContent>" to "<w:p/><w:p/><w:p/></w:txbxContent>",
            "</w:txbxContent>" to "<w:tbl/></w:txbxContent>",
        )) {
            val modified = optional.replaceFirst(original, replacement)
            assertTrue(modified != optional, replacement)
            assertThrows(IllegalStateException::class.java, { read(modified) }, replacement)
        }
    }

    @Test
    fun `a fixed body group prints its filled path through a transparent label`() {
        val fixed = group.removePrefix("<w:r>").removeSuffix("</w:r>")
            .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
            .replace("relativeFrom=\"paragraph\"><wp:posOffset>25400", "relativeFrom=\"page\"><wp:posOffset>9144000")
            .replace("<a:graphic>", "<wp:cNvGraphicFramePr><a:graphicFrameLocks/></wp:cNvGraphicFramePr><a:graphic>")
            .replace("<wpg:wgp>", "<wpg:wgp><wpg:cNvGrpSpPr><a:grpSpLocks/></wpg:cNvGrpSpPr>")
            .replace("FOOTER ART", "SHAPE LABEL")
        val support = NativeWordFeatureSupport(temporary)

        fun document(drawing: String, onNextPage: Boolean = false): ByteArray {
            val parts = PdfFixture.unzip(source()).toMutableMap()
            val pageBreak = if (onNextPage) "<w:pPr><w:pageBreakBefore/></w:pPr>" else ""
            val paragraph = """<w:p $namespaces xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                xmlns:wpg="${WordFilledShapeGroup.namespace}">$pageBreak<w:r><mc:AlternateContent>
                <mc:Choice Requires="wpg">$drawing</mc:Choice><mc:Fallback><w:t>Unused fallback</w:t></mc:Fallback>
                </mc:AlternateContent></w:r><w:r><w:t>Body anchor</w:t></w:r></w:p>"""
            parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
                .replaceFirst("</w:p>", "</w:p>$paragraph").toByteArray()
            return PdfFixture.zip(parts)
        }

        fun render(drawing: String): BufferedImage {
            val output = try {
                support.generate(document(drawing), "standard")
            } catch (error: GenerationException) {
                throw AssertionError(error.diagnostics.joinToString { it.sourceContext?.explanation ?: it.code.toString() }, error)
            }
            return Loader.loadPDF(output).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains("SHAPE LABEL"))
                assertTrue(text.contains("Body anchor"))
                assertFalse(text.contains("Unused fallback"))
                PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            }
        }

        val explicit = render(fixed)
        val implicit = render(fixed.replace("<a:prstGeom prst=\"rect\"/><a:noFill/>", "<a:prstGeom prst=\"rect\"/>"))
        assertEquals(Color(0x3F, 0x2A, 0x56).rgb, implicit.getRGB(1000, 1450))
        assertImagesMatch(explicit, implicit, "Transparent group label") {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
        val moved = support.generate(document(fixed, onNextPage = true), "standard")
        Loader.loadPDF(moved).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val renderer = PDFRenderer(pdf)
            assertEquals(Color.WHITE.rgb, renderer.renderImageWithDPI(0, 144f).getRGB(1000, 1450))
            assertEquals(Color(0x3F, 0x2A, 0x56).rgb, renderer.renderImageWithDPI(1, 144f).getRGB(1000, 1450))
        }
        assertThrows(GenerationException::class.java) {
            support.generate(document(fixed.replace("<wp:posOffset>9144000", "<wp:posOffset>10160000")), "standard")
        }
    }

    @Test
    fun `paragraph spacing preserves the origin of qualified grouped artwork`() {
        val support = NativeWordFeatureSupport(temporary)
        val drawing = group.replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
            .replace("FOOTER ART", "ARTLABEL")
        for (wrap in listOf("wrapNone", "wrapTopAndBottom")) {
            val artwork = drawing.replace("wrapNone", wrap)

            fun positions(before: Int) = Loader.loadPDF(support.generate(
                PdfFixture.zip(PdfFixture.unzip(source()).toMutableMap().apply {
                    val spacing = """<w:pPr><w:spacing w:before="$before"/></w:pPr>"""
                    val host = """<w:p $namespaces>$spacing$artwork</w:p><w:p><w:r><w:t>AFTERART</w:t></w:r></w:p>"""
                    this["word/document.xml"] = getValue("word/document.xml").decodeToString()
                        .replaceFirst("</w:p>", "</w:p>$host").toByteArray()
                }), "standard",
            )).use { pdf -> support.positions(pdf, Regex("ARTLABEL|AFTERART")) }

            val original = positions(0)
            val oneTwip = positions(1)
            assertEquals(original.getValue("ARTLABEL"), oneTwip.getValue("ARTLABEL"))
            assertEquals(original.getValue("AFTERART").y, oneTwip.getValue("AFTERART").y, .11f)
        }
    }

    @Test
    fun `the DrawingML cover in its final section keeps the panel caption and both logos`() {
        fun transform(x: Int, y: Int, width: Int, height: Int) =
            """<a:xfrm><a:off x="${x * 12700}" y="${y * 12700}"/><a:ext cx="${width * 12700}" cy="${height * 12700}"/></a:xfrm>"""
        val panel = """<wps:wsp><wps:cNvPr id="11"/><wps:cNvSpPr/><wps:spPr>${transform(0, 0, 500, 720)}
            <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="5CAAB2"/></a:solidFill><a:ln><a:noFill/></a:ln>
            </wps:spPr><wps:bodyPr/></wps:wsp>"""
        val caption = """<wps:wsp><wps:cNvPr id="12"/><wps:cNvSpPr txBox="1"/><wps:spPr>${transform(220, 680, 150, 25)}
            <a:prstGeom prst="rect"/><a:noFill/></wps:spPr><wps:txbx><w:txbxContent><w:p>
              <w:hyperlink r:id="coverLink"><w:r><w:t>Cover caption</w:t></w:r></w:hyperlink>
            </w:p></w:txbxContent></wps:txbx><wps:bodyPr lIns="0" rIns="0" tIns="0" bIns="0"><a:noAutofit/></wps:bodyPr></wps:wsp>"""
        val originalLogo = picture.substringAfter("<pic:pic>").substringBefore("</pic:pic>")
        fun logo(id: Int, relation: String, x: Int) = "<pic:pic>" + originalLogo.replace("id=\"1\"", "id=\"$id\"")
            .replace("r:embed=\"logo\"", "r:embed=\"$relation\"")
            .replace(Regex("<a:xfrm>.*?</a:xfrm>", RegexOption.DOT_MATCHES_ALL), transform(x, 680, 40, 20)) + "</pic:pic>"
        val wpg = WordFilledShapeGroup.namespace
        val artwork = """<w:r><mc:AlternateContent><mc:Choice Requires="wpg"><w:drawing>
          <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="20"
            behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>-152400</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>-152400</wp:posOffset></wp:positionV>
            <wp:extent cx="6350000" cy="9144000"/><wp:wrapNone/><wp:docPr id="10" name="Cover"/>
            <a:graphic><a:graphicData uri="$wpg"><wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/>
              <a:ext cx="6350000" cy="9144000"/><a:chOff x="0" y="0"/><a:chExt cx="6350000" cy="9144000"/>
            </a:xfrm></wpg:grpSpPr>$panel$caption${logo(13, "logo", 24)}${logo(14, "secondLogo", 432)}
            </wpg:wgp></a:graphicData></a:graphic></wp:anchor></w:drawing></mc:Choice>
            <mc:Fallback><w:t>Fallback text</w:t></mc:Fallback></mc:AlternateContent></w:r>"""
        val section = """<w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:left="720" w:right="720"
            w:top="720" w:bottom="720" w:header="0" w:footer="0" w:gutter="0"/></w:sectPr>"""
        val parts = PdfFixture.unzip(source(footerPictures = true)).toMutableMap()
        val document = """<w:document $namespaces xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:wpg="$wpg">
            <w:body><w:p><w:r><w:t>Opening page</w:t></w:r></w:p><w:p><w:pPr>$section</w:pPr></w:p>
            <w:p>$artwork</w:p><w:p/>$section</w:body></w:document>"""
        parts["word/document.xml"] = document.toByteArray()
        val relationshipPart = "word/_rels/document.xml.rels"
        parts[relationshipPart] = parts.getValue(relationshipPart).decodeToString().replace("</Relationships>", """
            <Relationship Id="logo" Type="$rel/image" Target="media/logo.png"/>
            <Relationship Id="secondLogo" Type="$rel/image" Target="media/second.png"/>
            <Relationship Id="coverLink" Type="$rel/hyperlink" Target="https://example.test/cover" TargetMode="External"/>
            </Relationships>
        """.trimIndent()).toByteArray()
        val output = NativeWordFeatureSupport(temporary).generate(PdfFixture.zip(parts), "standard")
        Loader.loadPDF(output).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val text = PDFTextStripper().getText(pdf)
            assertTrue(text.contains("Cover caption"))
            assertFalse(text.contains("Fallback text"))
            val renderer = PDFRenderer(pdf)
            assertEquals(Color.WHITE.rgb, renderer.renderImageWithDPI(0, 72f).getRGB(30, 30))
            val cover = renderer.renderImageWithDPI(1, 72f)
            assertEquals(Color(92, 170, 178).rgb, cover.getRGB(30, 30))
            assertEquals(Color.BLUE.rgb, cover.getRGB(75, 710))
            assertEquals(Color.GREEN.rgb, cover.getRGB(475, 710))
            val destinations = pdf.getPage(1).annotations.filterIsInstance<PDAnnotationLink>()
                .mapNotNull { (it.action as? PDActionURI)?.uri }.toSet()
            assertEquals(setOf("https://example.test/cover"), destinations)
        }
    }

    private val group = """<w:r><w:drawing xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
            <wp:anchor simplePos="0" relativeHeight="100" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>4318000</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="paragraph"><wp:posOffset>25400</wp:posOffset></wp:positionV>
            <wp:extent cx="2667000" cy="381000"/><wp:wrapNone/><wp:docPr id="3" name="Footer artwork"/>
            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"><wpg:wgp>
            <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="2667000" cy="381000"/>
            <a:chOff x="0" y="0"/><a:chExt cx="2667000" cy="381000"/></a:xfrm></wpg:grpSpPr>
            <wps:wsp><wps:cNvSpPr/><wps:spPr><a:xfrm rot="10800000"><a:off x="0" y="0"/><a:ext cx="2667000" cy="381000"/></a:xfrm>
            <a:custGeom><a:pathLst><a:path w="210" h="30"><a:moveTo><a:pt x="0" y="0"/></a:moveTo>
            <a:lnTo><a:pt x="195" y="0"/></a:lnTo>
            <a:cubicBezTo><a:pt x="210" y="0"/><a:pt x="210" y="30"/><a:pt x="195" y="30"/></a:cubicBezTo>
            <a:lnTo><a:pt x="0" y="30"/></a:lnTo><a:close/></a:path></a:pathLst></a:custGeom>
            <a:solidFill><a:srgbClr val="3F2A56"/></a:solidFill><a:ln><a:noFill/></a:ln></wps:spPr>
            <wps:style><a:lnRef idx="2"><a:schemeClr val="accent1"><a:shade val="50000"/></a:schemeClr></a:lnRef></wps:style>
            <wps:bodyPr/></wps:wsp>
            <wps:wsp><wps:cNvSpPr txBox="1"/><wps:spPr><a:xfrm><a:off x="254000" y="0"/><a:ext cx="2286000" cy="381000"/></a:xfrm>
            <a:prstGeom prst="rect"/><a:noFill/></wps:spPr><wps:txbx><w:txbxContent><w:p><w:r>
            <w:rPr><w:color w:val="FFFFFF"/></w:rPr><w:t>FOOTER ART</w:t></w:r></w:p><w:p/>
            </w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp></wpg:wgp></a:graphicData></a:graphic></wp:anchor></w:drawing></w:r>"""

    private fun findInk(image: BufferedImage, matches: (Color) -> Boolean): Pair<Int, Int> {
        for (y in 0 until image.height) for (x in 0 until image.width) {
            if (matches(Color(image.getRGB(x, y)))) return x to y
        }
        error("Expected coloured page-band object")
    }

    private fun rule(width: Int): String {
        val extent = "cx=\"${width * 12700}\" cy=\"0\""
        return """<w:r><w:drawing><wp:inline><wp:extent $extent/><wp:docPr id="2" name="Rule"/>
            <a:graphic><a:graphicData uri="$wps"><wps:wsp><wps:cNvCnPr/><wps:spPr>
            <a:xfrm><a:off x="0" y="0"/><a:ext $extent/></a:xfrm><a:prstGeom prst="line"><a:avLst/></a:prstGeom>
            <a:ln w="19050"><a:solidFill><a:srgbClr val="F68220"/></a:solidFill></a:ln>
            </wps:spPr><wps:bodyPr/></wps:wsp></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"""
    }

    private fun source(header: String? = null, footer: String? = null, footerPictures: Boolean = false): ByteArray {
        val parts = PdfFixture.parts()
        val overrides = mutableListOf<String>()
        val links = mutableListOf<String>()
        val refs = mutableListOf<String>()
        for ((band, local, content) in listOf(Triple("header", "hdr", header), Triple("footer", "ftr", footer))) {
            if (content == null) continue
            val name = "${band}1.xml"
            overrides += """<Override PartName="/word/$name" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.$band+xml"/>"""
            links += """<Relationship Id="$band" Type="$rel/$band" Target="$name"/>"""
            refs += """<w:${band}Reference w:type="default" r:id="$band"/>"""
            parts["word/$name"] = """<w:$local $namespaces>$content</w:$local>""".toByteArray()
        }
        if (header != null || footerPictures) {
            fun pictureBytes(color: Color): ByteArray {
                val image = BufferedImage(16, 8, BufferedImage.TYPE_INT_RGB)
                for (x in 0 until image.width) for (y in 0 until image.height) {
                    val pixel = if (footerPictures && color == Color.BLUE && x < 3) Color.RED else color
                    image.setRGB(x, y, pixel.rgb)
                }
                return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
            }
            parts["word/media/logo.png"] = pictureBytes(Color.BLUE)
            if (header != null) {
                parts["word/_rels/header1.xml.rels"] = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="logo" Type="$rel/image" Target="media/logo.png"/></Relationships>""".toByteArray()
            }
            if (footerPictures) {
                parts["word/media/second.png"] = pictureBytes(Color.GREEN)
                parts["word/_rels/footer1.xml.rels"] = """
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="logo" Type="$rel/image" Target="media/logo.png"/>
                      <Relationship Id="secondLogo" Type="$rel/image" Target="media/second.png"/>
                    </Relationships>
                """.trimIndent().toByteArray()
            }
            overrides += """<Default Extension="png" ContentType="image/png"/>"""
        }
        fun rewrite(name: String, edit: (String) -> String) { parts[name] = edit(parts.getValue(name).decodeToString()).toByteArray() }
        rewrite("[Content_Types].xml") { it.replace("</Types>", overrides.joinToString("") + "</Types>") }
        rewrite("word/_rels/document.xml.rels") { it.replace("</Relationships>", links.joinToString("") + "</Relationships>") }
        rewrite("word/styles.xml") { it.replace("DejaVu Sans", "Liberation Sans") }
        rewrite("word/document.xml") { it.replace("<w:document ", "<w:document xmlns:r=\"$rel\" ")
            .replace("<w:sectPr>", "<w:sectPr>${refs.joinToString("")}")
            .replace("<w:pgMar ", "<w:pgMar w:header=\"360\" w:footer=\"360\" ")
            .replace("Hello {name}", "Body text") }
        return PdfFixture.zip(parts)
    }

    private companion object {
        const val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        val namespaces = """xmlns:w="${PdfFixture.W}" xmlns:r="$rel" xmlns:wps="$wps" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture""" + '"'
        val picture = """<w:r><w:drawing><wp:inline><wp:extent cx="1219200" cy="609600"/><wp:docPr id="1" name="Logo"/>
          <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic>
          <pic:nvPicPr><pic:cNvPr id="1" name="Logo"/><pic:cNvPicPr/></pic:nvPicPr>
          <pic:blipFill><a:blip r:embed="logo"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>
          <pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1219200" cy="609600"/></a:xfrm>
          <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"""
    }
}
