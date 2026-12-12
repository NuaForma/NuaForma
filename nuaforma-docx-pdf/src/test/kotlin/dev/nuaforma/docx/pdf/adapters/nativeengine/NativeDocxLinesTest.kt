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
