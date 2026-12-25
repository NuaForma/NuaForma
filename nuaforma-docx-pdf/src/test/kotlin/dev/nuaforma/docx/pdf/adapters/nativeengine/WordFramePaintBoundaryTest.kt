package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordFramePaintBoundaryTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val declaration = """
        xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
        xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        xmlns:f="urn:foreign"
    """.trimIndent()
    private val outlineRef = """<a:lnRef idx="2"><a:schemeClr val="dk1"/></a:lnRef>"""
    private val explicit = """<a:ln><a:solidFill><a:sysClr val="windowText" lastClr="000000"/></a:solidFill></a:ln>"""
    private val outline = """<a:ln w="25400"><a:solidFill><a:srgbClr val="216487"/></a:solidFill></a:ln>"""
    private val theme = "<a:theme $declaration><a:themeElements><a:fmtScheme><a:lnStyleLst>" +
        outline.repeat(3) + "</a:lnStyleLst></a:fmtScheme></a:themeElements></a:theme>"
    private val refs = listOf("lnRef", "fillRef", "effectRef").joinToString("") {
        """<a:$it idx="0"><a:schemeClr val="accent1"/></a:$it>"""
    }
    private val fonts = """<w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/>"""
    private val color = """<w:color w:val="2865A3"/>"""
    private val wordRun = "<w:r><w:rPr>$fonts$color</w:rPr><w:t>Café</w:t></w:r>"
    private val shape = """
        <wps:wsp $declaration>
          <wps:spPr><a:noFill/><a:ln><a:noFill/></a:ln></wps:spPr>
          <wps:bodyPr><a:noAutofit/></wps:bodyPr>
          <wps:style>$refs<a:fontRef idx="minor"><a:schemeClr val="dk1"/></a:fontRef></wps:style>
          <wps:txbx><w:txbxContent><w:p>$wordRun</w:p></w:txbxContent></wps:txbx>
        </wps:wsp>
    """.trimIndent()

    @Test
    fun `only plain fixed Latin text can use the dark frame fallback`() {
        assertTrue(inactive(shape))
        assertTrue(inactive(shape.replace("<w:p>$wordRun</w:p>", "<w:p/>")))
        for ((before, after) in listOf(
            fonts to """<w:rFonts w:ascii="Liberation Sans"/>""",
            fonts to """<w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:hAnsiTheme="minorHAnsi"/>""",
            fonts to "",
            color to "",
            color to """<w:color w:val="auto"/>""",
        )) {
            assertTrue(inactive(shape.replaceFirst(before, after)), after)
        }
        val incompatible = listOf(
            "<wps:spPr><a:noFill/><a:ln><a:noFill/></a:ln></wps:spPr>" to "<f:spPr/>",
            "<a:ln>" to """<a:ln w="0">""",
            "<a:ln>" to "<a:ln>text",
            "<a:ln>" to "<a:ln><a:round/>",
            "<a:ln><a:noFill/>" to "<a:ln><f:noFill/>",
            "<wps:spPr><a:noFill/>" to "<wps:spPr><a:solidFill/>",
            "<wps:spPr><a:noFill/>" to """<wps:spPr><a:noFill f:extra="true"/>""",
            "<wps:bodyPr><a:noAutofit/>" to "<wps:bodyPr><a:spAutoFit/>",
            "<wps:bodyPr><a:noAutofit/>" to "<wps:bodyPr><a:noAutofit>text</a:noAutofit>",
            "<w:txbxContent><w:p>$wordRun</w:p></w:txbxContent>" to "<w:txbxContent/>",
            "<w:p>$wordRun</w:p>" to "<f:p>$wordRun</f:p>",
            "<w:p>$wordRun</w:p>" to "<w:tbl/>",
            "<w:p>$wordRun</w:p>" to "<w:p><f:bookmarkStart/>$wordRun</w:p>",
            "<w:p>$wordRun</w:p>" to "<w:p><w:fldSimple/>$wordRun</w:p>",
            "<w:r><w:rPr>" to "<w:r><w:rPr><w:rtl/>",
            "<w:r><w:rPr>" to "<w:r><w:rPr><w:cs/>",
            "<w:t>Café</w:t>" to "<w:tab/><w:t>Cafe</w:t>",
            "<w:t>Café</w:t>" to "<w:t/>",
            "<w:t>Café</w:t>" to "<w:t>Café<f:extra/></w:t>",
            "Café" to "Ž",
            "Café" to "漢",
            fonts to """<w:rFonts w:ascii="" w:hAnsi="Liberation Sans"/>""",
            """<a:schemeClr val="dk1"/>""" to """<f:schemeClr val="dk1"/>""",
            """<a:schemeClr val="dk1"/>""" to """<a:srgbClr val="dk1"/>""",
            """<a:schemeClr val="dk1"/>""" to """<a:schemeClr val="dk1" f:extra="0"/>""",
            """<a:schemeClr val="dk1"/>""" to """<a:schemeClr val="dk1"><a:shade val="50"/></a:schemeClr>""",
            """<a:schemeClr val="dk1"/>""" to """<a:schemeClr val="dk1">text</a:schemeClr>""",
        )
        for ((before, after) in incompatible) {
            assertTrue(before in shape)
            val modified = shape.replaceFirst(before, after)
            assertFalse(inactive(modified), after)
        }
    }

    @Test
    fun `a solid fixed callout accepts horizontal Japanese text without admitting other scripts`() {
        val paint = shape.replaceFirst("<a:noFill/>", """<a:prstGeom prst="wedgeRectCallout"/>
            <a:solidFill><a:srgbClr val="AACCEE"/></a:solidFill>""", ignoreCase = false)
            .replace("Café", "日本語・文章※")
        assertTrue(inactive(paint))
        assertFalse(inactive(paint.replace("wedgeRectCallout", "rect")))
        assertFalse(inactive(paint.replace("日本語・文章※", "עברית")))
    }

    @Test
    fun `a rectangular callout reserves its pointer and stroke outside the text rectangle`() {
        fun callout(x: Int, y: Int) = element("""<a:prstGeom prst="wedgeRectCallout"><a:avLst>
            <a:gd name="adj1" fmla="val $x"/><a:gd name="adj2" fmla="val $y"/></a:avLst></a:prstGeom>""")
        val left = WordWedgeCallout.read(callout(-73_144, -62_140), 180f, 80f, 2f, ::reject)
        val leftTip = left.path.segments.minBy { it.end.x }.end
        assertEquals(-41.6592f, leftTip.x - left.extensions.left, .001f)
        assertEquals(-9.712f, leftTip.y - left.extensions.top, .001f)
        assertTrue(left.extensions.left > 42f)
        assertTrue(left.extensions.top > 10f)
        val bottom = WordWedgeCallout.read(callout(64_000, 78_000), 180f, 80f, 2f, ::reject)
        val bottomTip = bottom.path.segments.maxBy { it.end.y }.end
        assertEquals(205.2f, bottomTip.x - bottom.extensions.left, .001f)
        assertEquals(102.4f, bottomTip.y - bottom.extensions.top, .001f)
        assertTrue(bottom.extensions.right > 26f)
        assertTrue(bottom.extensions.bottom > 23f)
        assertThrows(IllegalArgumentException::class.java) {
            val duplicate = element("""<a:prstGeom prst="wedgeRectCallout"><a:avLst>
                <a:gd name="adj1" fmla="val 1"/><a:gd name="adj1" fmla="val 2"/></a:avLst></a:prstGeom>""")
            WordWedgeCallout.read(duplicate, 180f, 80f, 2f, ::reject)
        }
    }

    @Test
    fun `direct RGB frame fills and outlines resolve Word luminance transforms`() {
        val colors = WordThemeColors(null, ::reject)
        fun paint(transforms: String) = """<a:solidFill><a:srgbClr val="4F81BD">$transforms</a:srgbClr></a:solidFill>"""
        val modulation = """<a:lumMod val="20000"/>"""
        val offset = """<a:lumOff val="80000"/>"""
        val tint = element("<wps:spPr>${paint(modulation + offset)}</wps:spPr>")
        val darkened = element("""<a:ln w="12700">${paint("<a:lumMod val='60000'/>")}</a:ln>""")

        assertEquals(PdfColor(220, 230, 242), WordFramePaint.fill(tint, colors, ::reject))
        assertEquals(PdfBorder(1f, PdfColor(44, 77, 117)), WordFramePaint.stroke(darkened, colors, ::reject))

        for (invalid in listOf(offset + modulation, modulation.repeat(2), modulation + offset + offset,
            modulation + """<a:alpha val="60000"/>""", """<a:lumMod val="100001"/>""")) {
            assertThrows(IllegalArgumentException::class.java) {
                WordFramePaint.fill(element("<wps:spPr>${paint(invalid)}</wps:spPr>"), colors, ::reject)
            }
        }
    }

    @Test
    fun `table-cell lines can keep a theme width and override its color`() {
        val embedded = xml.read(theme.toByteArray())
        val colors = WordThemeColors(null, ::reject)
        val ref = element(outlineRef)
        val direct = element(explicit)
        assertEquals(PdfBorder(2f, PdfColor(0, 0, 0)), WordFramePaint.cellOutline(direct, ref, embedded, colors, ::reject))
        assertEquals(PdfBorder(2f, PdfColor(33, 100, 135)), WordFramePaint.outline(ref, null, embedded, colors, ::reject))
        val noInk = xml.read(theme.replace(outline, """<a:ln><a:noFill/></a:ln>""").toByteArray())
        assertNull(WordFramePaint.outline(ref, null, noInk, colors, ::reject))
        assertThrows(IllegalArgumentException::class.java) {
            WordFramePaint.cellOutline(direct, ref, noInk, colors, ::reject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WordFramePaint.outline(ref, direct, embedded, colors, ::reject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WordFramePaint.outline(ref, null, null, colors, ::reject)
        }
        val invalidTheme = listOf(
            theme.replace("<a:lnStyleLst>", """<a:lnStyleLst f:extra="0">"""),
            theme.replace("<a:lnStyleLst>", "<a:lnStyleLst>text"),
            theme.replace(outline.repeat(3), outline.repeat(2)),
            theme.replaceFirst(outline, "<a:other/>"),
            theme.replace("a:fmtScheme", "a:form"),
        )
        for (invalid in invalidTheme) {
            assertThrows(IllegalArgumentException::class.java) {
                WordFramePaint.outline(ref, null, xml.read(invalid.toByteArray()), colors, ::reject)
            }
        }
        for (index in listOf("x", "4", "-1")) {
            assertThrows(IllegalArgumentException::class.java) {
                WordFramePaint.outline(element(outlineRef.replace("idx=\"2\"", "idx=\"$index\"")), null, embedded, colors, ::reject)
            }
        }
    }

    @Test
    fun `rounded corners allow one bounded adjustment and leave default Word geometry intact`() {
        val standard = """<a:prstGeom prst="roundRect"/>"""
        val adjusted = """<a:prstGeom prst="roundRect"><a:avLst><a:gd name="adj" fmla="val 50000"/></a:avLst></a:prstGeom>"""
        assertEquals(.16667f, WordFramePaint.roundedCornerScale(element(standard), ::reject))
        assertEquals(.5f, WordFramePaint.roundedCornerScale(element(adjusted), ::reject))
        assertEquals(0f, WordFramePaint.roundedCornerScale(element(adjusted.replace("50000", "0")), ::reject))
        val invalid = listOf(
            standard.replace("roundRect", "rect"),
            standard.replace("<a:prstGeom ", """<a:prstGeom f:visible="1" """),
            standard.replace("/>", ">text</a:prstGeom>"),
            adjusted.replace("avLst", "ahLst"),
            adjusted.replace("<a:avLst>", """<a:avLst f:extra="1">"""),
            adjusted.replace("<a:avLst>", "<a:avLst>text"),
            adjusted.replace("</a:avLst>", "<a:gd/></a:avLst>"),
            adjusted.replace("a:gd", "f:gd"),
            adjusted.replace("""name="adj"""", """name="other""""),
            adjusted.replace("""fmla="val 50000"""", """fmla="val 50001""""),
            adjusted.replace("""fmla="val 50000"""", """fmla="*/ 1 1 1""""),
            adjusted.replace("""fmla="val 50000"/>""", """fmla="val 50000"><a:gd/></a:gd>"""),
            adjusted.replace("""fmla="val 50000"/>""", """fmla="val 50000">text</a:gd>"""),
        )
        for (invalidGeometry in invalid) {
            assertThrows(IllegalArgumentException::class.java, {
                WordFramePaint.roundedCornerScale(element(invalidGeometry), ::reject)
            }, invalidGeometry)
        }
    }

    @Test
    fun `a passive compound outline inset cannot hide active endpoints or paint`() {
        val line = """<a:ln cmpd="dbl" w="50800"><a:noFill/><a:miter lim="800000"/><a:headEnd/><a:tailEnd/></a:ln>"""
        assertEquals(2f, WordFramePaint.hiddenCompoundInset(element(line)))
        for ((original, replacement) in listOf(
            """w="50800"""" to """w="76201"""",
            """w="50800"""" to """w="wide"""",
            """cmpd="dbl"""" to """cmpd="sng"""",
            """cmpd="dbl"""" to """cmpd="dbl" extra="1"""",
            "<a:noFill/>" to "<a:solidFill/>",
            "<a:noFill/>" to "text<a:noFill/>",
            "<a:headEnd/>" to """<a:headEnd type="triangle"/>""",
            "<a:tailEnd/>" to """<a:tailEnd type="triangle"/>""",
            "<a:miter " to "<a:round ",
            """lim="800000"""" to """lim="799999"""",
            """<a:miter lim="800000"/>""" to """<a:miter lim="800000"><a:rect/></a:miter>""",
            """<a:miter lim="800000"/>""" to """<a:miter lim="800000">text</a:miter>""",
        )) {
            assertNull(WordFramePaint.hiddenCompoundInset(element(line.replaceFirst(original, replacement))), replacement)
        }
    }

    private fun inactive(value: String): Boolean {
        val node = xml.read(value.toByteArray())
        return WordFramePaint.hasQualifiedShapeStyle(node.elements().single { it.name.localPart == "style" }, node)
    }

    private fun element(value: String): XmlElement =
        xml.read("<root $declaration>$value</root>".toByteArray()).elements().single()

    private fun reject(node: XmlElement, message: String): Nothing =
        throw IllegalArgumentException("${node.name.localPart}: $message")
}
