package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeDocxLinesTest {
    private val page = PdfPage(600f, 800f, PdfMargins(60f, 60f, 60f, 60f))
    private var current: XmlElement? = null
    private val reader = NativeDocxLines({ current = it }) { throw IllegalArgumentException(it) }
    private val noTheme = WordThemeColors(null) { _, message -> throw IllegalArgumentException(message) }
    private fun xml(body: String) = ConversionXml(GenerationContext()).read("""<w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:v="urn:schemas-microsoft-com:vml">$body</w:pict>""".toByteArray())
    private fun vml(style: String = "position:absolute", from: String = "1in,2cm", to: String = "144pt,20mm", extra: String = "", child: String = "") =
        xml("""<v:line from="$from" to="$to" style="$style" $extra>$child</v:line>""")

    private fun customHorizontalLine(endpoint: Int = 9085, extraCommand: String = "") = """
        <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
          <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="1" behindDoc="0"
              locked="0" layoutInCell="1" allowOverlap="1">
            <wp:simplePos x="0" y="0"/>
            <wp:positionH relativeFrom="page"><wp:posOffset>914400</wp:posOffset></wp:positionH>
            <wp:positionV relativeFrom="page"><wp:posOffset>1270000</wp:posOffset></wp:positionV>
            <wp:extent cx="1524000" cy="1270"/><wp:wrapNone/><wp:docPr id="1" name="Line"/>
            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
              <wps:wsp><wps:cNvSpPr><a:spLocks/></wps:cNvSpPr><wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="1524000" cy="1270"/></a:xfrm>
                <a:custGeom><a:avLst/><a:gdLst><a:gd name="T0" fmla="*/ 0 w 9085"/></a:gdLst><a:ahLst/>
                 <a:cxnLst><a:cxn ang="0"><a:pos x="T0" y="0"/></a:cxn></a:cxnLst>
                 <a:rect l="0" t="0" r="r" b="b"/><a:pathLst><a:path w="9085">
                  <a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="$endpoint" y="0"/></a:lnTo>$extraCommand
                 </a:path></a:pathLst></a:custGeom>
                <a:noFill/><a:ln w="6096"><a:solidFill><a:srgbClr val="000000"/></a:solidFill>
                 <a:prstDash val="solid"/><a:round/><a:headEnd/><a:tailEnd/></a:ln>
              </wps:spPr><wps:bodyPr><a:noAutofit/></wps:bodyPr></wps:wsp>
            </a:graphicData></a:graphic>
          </wp:anchor>
        </w:drawing>
    """.trimIndent()

    @Test
    fun `an unconnected header line uses its saved endpoints and a simple theme stroke`() {
        val parser = ConversionXml(GenerationContext())
        val drawing = """
            <w:drawing xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
              xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
              xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
              <wp:anchor relativeHeight="1" simplePos="0" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
                <wp:simplePos x="0" y="0"/>
                <wp:positionH relativeFrom="column"><wp:posOffset>-190500</wp:posOffset></wp:positionH>
                <wp:positionV relativeFrom="page"><wp:posOffset>635000</wp:posOffset></wp:positionV>
                <wp:extent cx="1524000" cy="6350"/><wp:wrapNone/><wp:docPr id="1" name="Header rule"/>
                <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                  <wps:wsp><wps:cNvCnPr/><wps:spPr>
                    <a:xfrm flipH="1" flipV="1"><a:off x="0" y="0"/><a:ext cx="1523365" cy="1270"/></a:xfrm>
                    <a:prstGeom prst="line"><a:avLst/></a:prstGeom><a:ln/>
                  </wps:spPr><wps:style>
                    <a:lnRef idx="2"><a:schemeClr val="accent2"/></a:lnRef><a:fillRef idx="0"/>
                    <a:effectRef idx="1"/><a:fontRef idx="minor"/>
                  </wps:style><wps:bodyPr/></wps:wsp>
                </a:graphicData></a:graphic>
              </wp:anchor>
            </w:drawing>
        """.trimIndent()
        val themeDefinition = """
            <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:themeElements>
              <a:clrScheme><a:accent2><a:srgbClr val="2A639C"/></a:accent2></a:clrScheme>
              <a:fmtScheme><a:lnStyleLst><a:ln/><a:ln w="12700" cap="flat" cmpd="sng" algn="ctr">
                <a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:prstDash val="solid"/><a:miter lim="800000"/>
              </a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst></a:fmtScheme>
            </a:themeElements></a:theme>
        """.trimIndent()
        fun read(xml: String, themeText: String = themeDefinition, header: Boolean = true): PdfLineDrawing {
            val theme = parser.read(themeText.toByteArray())
            val colors = WordThemeColors(theme) { _, message -> throw IllegalArgumentException(message) }
            return reader.drawing(parser.read(xml.toByteArray()), page, header = header, theme = theme, colors = colors).single()
        }
        val line = read(drawing)
        assertFalse(line.pageX)
        assertTrue(line.pageY)
        assertTrue(line.clipAtPageEdge)
        assertEquals(105f, line.fromX, .001f)
        assertEquals(-15f, line.toX, .001f)
        assertEquals(50.5f, line.fromY, .001f)
        assertEquals(50f, line.toY, .001f)
        assertEquals(PdfLineStroke(1f, PdfColor(0x2A, 0x63, 0x9C)), line.stroke)

        val explicit = drawing.replace(Regex("""<wps:style>.*?</wps:style>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace("<a:ln/>", """<a:ln w="12700"><a:solidFill><a:schemeClr val="accent2"/></a:solidFill></a:ln>""")
        assertEquals(line, read(explicit))
        assertThrows(IllegalArgumentException::class.java) { read(drawing, header = false) }
        assertThrows(IllegalArgumentException::class.java) {
            read(drawing.replace("<wps:cNvCnPr/>", """<wps:cNvCnPr><a:stCxn id="2" idx="1"/></wps:cNvCnPr>"""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(drawing, themeDefinition.replace("<a:effectLst/>", "<a:effectLst><a:outerShdw/></a:effectLst>"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(drawing.replace("1523365", "1400000"))
        }
    }

    @Test
    fun `saved horizontal custom line uses its literal path rather than connector guides`() {
        val drawing = ConversionXml(GenerationContext()).read(customHorizontalLine().toByteArray())
        assertTrue(reader.isLine(drawing))
        val line = reader.drawing(drawing, page).single()
        assertEquals(72f, line.fromX, .001f)
        assertEquals(192f, line.toX, .001f)
        assertEquals(100f, line.fromY, .001f)
        assertEquals(100f, line.toY, .001f)
        assertEquals(.48f, line.stroke.width, .001f)
    }

    @Test
    fun `a two-point custom stroke has no fill area and keeps the inactive default text warp`() {
        val parser = ConversionXml(GenerationContext())
        val implicit = customHorizontalLine(endpoint = 6800).replace("<a:noFill/>", "")
            .replace("<a:noAutofit/>", """<a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>""")
        val drawing = parser.read(implicit.toByteArray())
        assertTrue(reader.isLine(drawing))
        val explicit = reader.drawing(parser.read(customHorizontalLine(endpoint = 6800).toByteArray()), page)
        assertEquals(explicit, reader.drawing(drawing, page))
        assertThrows(IllegalArgumentException::class.java) {
            reader.drawing(parser.read(implicit.replace("textNoShape", "textCircle").toByteArray()), page)
        }
        val textShape = implicit.replace("</wps:spPr>", "</wps:spPr><wps:txbx/>")
        assertFalse(reader.isLine(parser.read(textShape.toByteArray())))
    }

    @Test
    fun `a wrapped horizontal path with zero leading clearance uses the identical anchor coordinate`() {
        val xml = customHorizontalLine()
            .replace("<wp:wrapNone/>", "<wp:wrapTopAndBottom/>")
            .replace("<wp:positionV relativeFrom=\"page\"><wp:posOffset>1270000",
                "<wp:positionV relativeFrom=\"paragraph\"><wp:posOffset>202644")
        val drawing = ConversionXml(GenerationContext()).read(xml.toByteArray())
        val line = reader.drawing(drawing, page, topLevelBody = true).single()
        assertEquals(202644f / 12_700f, line.fromY)
        assertEquals(line.fromY, line.toY)
        assertEquals(line.fromY, line.paragraphWrap?.top)
    }

    @Test
    fun `closed or out of bounds custom paths are not interpreted as lines`() {
        val parser = ConversionXml(GenerationContext())
        assertFalse(reader.isLine(parser.read(customHorizontalLine(endpoint = 9200).toByteArray())))
        assertFalse(reader.isLine(parser.read(customHorizontalLine(extraCommand = "<a:close/>").toByteArray())))
        val unstroked = customHorizontalLine().replace("<a:path w=\"9085\">", "<a:path w=\"9085\" stroke=\"0\">")
        assertThrows(IllegalArgumentException::class.java) {
            reader.drawing(parser.read(unstroked.toByteArray()), page)
        }
    }

    @Test
    fun `a short custom segment keeps its saved endpoint and Word system dash spacing`() {
        val drawing = ConversionXml(GenerationContext()).read(customHorizontalLine(endpoint = 6800)
            .replace("val=\"solid\"", "val=\"sysDash\"").toByteArray())
        assertTrue(reader.isLine(drawing))
        val line = reader.drawing(drawing, page).single()
        assertEquals(72f, line.fromX, .001f)
        assertEquals(72f + 120f * 6800 / 9085, line.toX, .001f)
        assertEquals(100f, line.toY, .001f)
        assertEquals(PdfLineStyle.DASHED, line.stroke.style)
        assertEquals(1.44f, line.stroke.dashOn ?: error("Missing dash length"), .001f)
        assertEquals(.48f, line.stroke.dashOff ?: error("Missing dash gap"), .001f)
    }

    @Test fun `VML physical units default anchors and explicit page or paragraph coordinates resolve`() {
        val default = reader.drawing(vml(), page).single()
        assertEquals(132f, default.fromX); assertEquals(72 / 2.54f * 2, default.fromY, .001f)
        assertTrue(default.pageX); assertFalse(default.pageY); assertEquals(.75f, default.stroke.width)
        val fixed = reader.drawing(vml("position:absolute;mso-position-horizontal-relative:page;mso-position-vertical-relative:margin;z-index:-1", extra = "strokeweight=\"2pt\" strokecolor=\"white\""), page).single()
        assertEquals(72f, fixed.fromX); assertEquals(default.fromY + 60f, fixed.fromY)
        assertTrue(fixed.pageY); assertTrue(fixed.behindText); assertEquals(PdfColor(255, 255, 255), fixed.stroke.color)
        val relative = reader.drawing(vml("position:absolute;margin-left:-2pt;margin-top:.5pt;mso-position-horizontal-relative:text", child = "<v:stroke dashstyle=\"shortDot\"/>"), page).single()
        assertEquals(70f, relative.fromX); assertEquals(default.fromY + .5f, relative.fromY)
        assertFalse(relative.pageX); assertEquals(PdfLineStyle.DOTTED, relative.stroke.style)
        val shortDash = reader.drawing(vml(extra = "strokeweight=\"1.5pt\"", child = "<v:stroke dashstyle=\"shortDash\"/>"), page).single().stroke
        assertEquals(4.5f, shortDash.dashOn); assertEquals(1.5f, shortDash.dashOff)
        assertTrue(reader.isLine(vml())); assertFalse(reader.isLine(xml("<v:rect/>")))
    }

    @Test
    fun `a wrapped VML pair uses one continuous horizontal stroke and its saved group height`() {
        val group = """<v:group xmlns:w10="urn:schemas-microsoft-com:office:word" coordorigin="1757,755" coordsize="6113,20"
            style="position:absolute;margin-left:87.85pt;margin-top:37.75pt;width:305.65pt;height:1pt;mso-position-horizontal-relative:page">
            <v:line from="1757,765" to="3283,765" style="position:absolute" strokeweight="1pt" strokecolor="#00aeef"/>
            <v:line from="3283,765" to="7870,765" style="position:absolute" strokeweight="1pt" strokecolor="#00aeef"/>
            <w10:wrap type="topAndBottom" anchorx="page"/></v:group>"""
        val line = reader.drawing(xml(group), page, topLevelBody = true).single()
        assertEquals(87.85f, line.fromX, .001f)
        assertEquals(393.5f, line.toX, .001f)
        assertEquals(38.25f, line.fromY, .001f)
        assertEquals(PdfLineWrap(37.75f, 38.75f), line.paragraphWrap)
        assertFalse(line.pageY)
        assertThrows(IllegalArgumentException::class.java) {
            reader.drawing(xml(group.replace("from=\"3283,765\"", "from=\"3284,765\"")), page, topLevelBody = true)
        }
    }

    @Test fun `VML invalid dimensions duplicate styles wrapping arrows and active children reject`() {
        val cases = listOf(
            vml("position:absolute;position:absolute"), vml("position:relative"),
            vml("position:absolute;unknown:1"), vml("invalid"),
            vml("position:absolute;mso-position-horizontal-relative:char"), vml(from = "1pt"),
            vml(from = "1px,2pt"), vml(extra = "href=\"https://invalid.example/\""),
            vml(child = "<v:stroke endarrow=\"block\"/>"), vml(child = "<v:fill/>"),
            vml(child = "<v:shadow on=\"t\" color=\"#509020\"/>"), vml(child = "<v:shadow/><v:shadow/>"),
            vml(child = "<v:stroke dashstyle=\"dashDot\"/>"), vml(extra = "strokecolor=\"not-a-color\""),
            xml("<v:rect from=\"0pt,0pt\"/>")
        )
        cases.forEach { value -> assertThrows(IllegalArgumentException::class.java) { reader.drawing(value, page) } }
        assertNotNull(current)
    }

    @Test fun `a stored VML line shadow color does not paint unless the shadow is enabled`() {
        val style = "<v:stroke dashstyle=\"shortDash\"/>"
        val plain = reader.drawing(vml(child = style), page).single()
        for (shadow in listOf("<v:shadow color=\"#509020\"/>", "<v:shadow on=\"f\" color=\"#509020\"/>")) {
            assertEquals(plain, reader.drawing(vml(child = style + shadow), page).single())
        }
    }

    @Test fun `a line inside a VML group identifies the group as the unsupported object`() {
        val group = xml("""<v:group coordsize="1000,1000"><v:line from="0,10" to="1000,10"/></v:group>""")
        val failure = assertThrows(IllegalArgumentException::class.java) { reader.drawing(group, page) }
        assertEquals("Grouped VML drawing with lines requires group geometry", failure.message)
        assertSame(group.elements().single(), current)
    }

    @Test
    fun `a fixed VML group maps its line through the saved coordinate space`() {
        val saved = """<v:group coordorigin="-100,200" coordsize="2000,500"
            style="position:absolute;margin-left:10pt;margin-top:20pt;width:100pt;height:50pt;z-index:-1;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
            <v:line style="position:absolute" from="0,250" to="1800,650" strokeweight="1.5pt" strokecolor="#204060"/>
            </v:group>""".trimIndent()
        val line = reader.drawing(xml(saved), page).single()
        assertEquals(PdfLineDrawing(15f, 25f, 105f, 65f, PdfLineStroke(1.5f, PdfColor(32, 64, 96)),
            pageX = true, pageY = true, behindText = true), line)
        for ((from, to) in listOf(
            "1800,650" to "1901,650",
            "2000,500" to "0,500",
            "width:100pt" to "width:600pt",
            "mso-position-vertical-relative:page" to "mso-position-vertical-relative:line",
            "</v:group>" to "<v:shape/></v:group>",
        )) {
            assertThrows(IllegalArgumentException::class.java) { reader.drawing(xml(saved.replace(from, to)), page) }
        }
    }

    @Test
    fun `nested VML line groups match a flattened group including stroke order`() {
        fun line(from: String, to: String, color: String, width: String = "1pt") =
            """<v:line style="position:absolute" from="$from" to="$to" strokecolor="$color" strokeweight="$width"/>"""
        val outer = """<v:group coordsize="600,500" coordorigin="100,200"
            style="position:absolute;margin-left:100pt;margin-top:100pt;width:180pt;height:150pt;z-index:-1;
            mso-position-horizontal-relative:page;mso-position-vertical-relative:page">"""
        val sibling = line("130,260", "670,560", "#496A35")
        val inner = """<v:group coordsize="300,200" coordorigin="50,10"
            style="position:absolute;left:200;top:270;width:300;height:200">"""
        val deepest = """<v:group coordsize="200,200" style="position:absolute;left:100;top:60;width:100;height:100">"""
        val nested = outer + sibling + inner + line("50,10", "350,210", "#1654B7", "1.5pt") +
            deepest + line("0,200", "200,0", "#B34521", "2pt") + "</v:group></v:group></v:group>"
        val flat = outer + sibling + line("200,270", "500,470", "#1654B7", "1.5pt") +
            line("250,420", "350,320", "#B34521", "2pt") + "</v:group>"
        assertEquals(reader.drawing(xml(flat), page), reader.drawing(xml(nested), page))

        for (invalid in listOf(
            nested.replace("left:200;", "left:99;"),
            nested.replace("left:100;top:60", "left:300;top:60"),
            nested.replace("left:100;top:60", "left:100;top:60;z-index:2"),
            nested.replace("200,0", "201,0"),
            nested.replace(deepest, deepest + deepest + deepest).replace("</v:group></v:group></v:group>",
                "</v:group></v:group></v:group></v:group></v:group>"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { reader.drawing(xml(invalid), page) }
        }
    }

    @Test
    fun `passive saved VML line group metadata preserves geometry and mixed artwork identifies its first member`() {
        val source = """<v:group coordsize="400,300"
            style="position:absolute;margin-left:100pt;margin-top:100pt;width:80pt;height:60pt;
                mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
            <v:group coordsize="200,200" style="position:absolute;left:100;top:50;width:200;height:200">
                <v:line style="position:absolute" from="0,100" to="200,100" strokeweight="1.5pt"/>
            </v:group></v:group>"""
        val saved = source.replaceFirst("<v:group", """<v:group xmlns:o="urn:schemas-microsoft-com:office:office"
            xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml" w14:anchorId="AB12CD34"
            o:spid="_x0000_s1026" o:gfxdata="UEsDBAAAAAAAAAAAAAAAAAAA"""".trimIndent())
            .replace("""<v:group coordsize="200,200"""", """<v:group o:spid="_x0000_s1027" coordsize="200,200"""")
            .replace("<v:line", """<v:line o:connectortype="straight" o:spid="_x0000_s1028"""")
        assertEquals(reader.drawing(xml(source), page), reader.drawing(xml(saved), page))
        for (invalid in listOf(saved.replace("straight", "elbow"), saved.replace("AB12CD34", "bad"),
            saved.replace("UEsDBA", "notzip"), saved.replace("o:spid=", "o:href="))) {
            assertThrows(IllegalArgumentException::class.java) { reader.drawing(xml(invalid), page) }
        }
        val mixed = xml(saved.replace("<v:line", "<v:shape/><v:line"))
        val error = assertThrows(IllegalArgumentException::class.java) { reader.drawing(mixed, page) }
        assertEquals("Mixed VML drawing groups with line and non-line objects are not qualified", error.message)
        assertEquals("shape", current?.name?.localPart)
    }

    @Test
    fun `a VML group resolves each margin anchor against its own page axis`() {
        fun group(horizontal: String, vertical: String, left: Int, top: Int) = xml("""
            <v:group coordsize="300,400" style="position:absolute;margin-left:${left}pt;margin-top:${top}pt;width:80pt;height:110pt;
                mso-position-horizontal-relative:$horizontal;mso-position-vertical-relative:$vertical">
              <v:line style="position:absolute" from="0,10" to="280,350"/>
            </v:group>""".trimIndent())

        assertEquals(reader.drawing(group("page", "page", 100, 30), page),
            reader.drawing(group("margin", "page", 40, 30), page))
        assertEquals(reader.drawing(group("page", "page", 40, 30), page),
            reader.drawing(group("page", "margin", 40, -30), page))
        assertEquals(reader.drawing(group("page", "page", 100, 90), page),
            reader.drawing(group("margin", "margin", 40, 30), page))
        assertThrows(IllegalArgumentException::class.java) { reader.drawing(group("margin", "page", -61, 30), page) }
        assertThrows(IllegalArgumentException::class.java) { reader.drawing(group("page", "margin", 40, 690), page) }
    }

    @Test fun `border cascade replaces individual edges and nil clears inherited decoration`() {
        fun borders(content: String) = ConversionXml(GenerationContext()).read("""<w:pBdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">$content</w:pBdr>""".toByteArray())
        val top = reader.borders(borders("<w:top w:val=\"single\"/>"), null, noTheme)
        assertEquals(1f, top.top!!.stroke.width)
        val both = reader.borders(borders("<w:bottom w:val=\"double\" w:sz=\"16\" w:space=\"3\"/>"), top, noTheme)
        assertEquals(top.top, both.top); assertEquals(6f, both.bottom!!.stroke.extent)
        val cleared = reader.borders(borders("<w:top w:val=\"none\"/><w:bottom w:val=\"nil\"/>"), both, noTheme)
        assertNull(cleared.top); assertNull(cleared.bottom)
        for (content in listOf("<w:bar w:val=\"single\"/>", "<w:top/><w:top/>", "<w:top w:val=\"single\" w:sz=\"bad\"/>", "<w:top w:val=\"single\" w:color=\"red\"/>", "<w:top w:val=\"single\"><w:child/></w:top>"))
            assertThrows(IllegalArgumentException::class.java) { reader.borders(borders(content), null, noTheme) }
    }

    @Test fun `paragraph border theme roles override stale saved RGB and allow one transform`() {
        val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
        val parser = ConversionXml(GenerationContext())
        val theme = WordThemeColors(parser.read("""
            <a:theme xmlns:a="$drawing"><a:themeElements><a:clrScheme>
            <a:accent1><a:srgbClr val="156082"/></a:accent1></a:clrScheme></a:themeElements></a:theme>
            """.trimIndent().toByteArray())) { _, message -> throw IllegalArgumentException(message) }
        fun bottom(attributes: String) = xml("""<w:pBdr><w:bottom w:val="single" w:color="C02040" $attributes/></w:pBdr>""")
            .elements().single().let { reader.borders(it, null, theme).bottom?.stroke?.color }
        assertEquals(PdfColor(21, 96, 130), bottom("""w:themeColor="accent1""""))
        assertEquals(PdfColor(69, 176, 225), bottom("""w:themeColor="accent1" w:themeTint="99""""))
        assertEquals(PdfColor(10, 48, 65), bottom("""w:themeColor="accent1" w:themeShade="80""""))
        assertEquals(PdfColor(192, 32, 64), bottom("""w:themeColor="none""""))
        for (invalid in listOf("""w:themeColor="fake"""", """w:themeTint="99"""", """w:themeColor="none" w:themeShade="99"""",
            """w:themeColor="accent1" w:themeTint="ZZ"""", """w:themeColor="accent1" w:themeTint="99" w:themeShade="80"""")) {
            assertThrows(IllegalArgumentException::class.java) { bottom(invalid) }
        }
    }

}
