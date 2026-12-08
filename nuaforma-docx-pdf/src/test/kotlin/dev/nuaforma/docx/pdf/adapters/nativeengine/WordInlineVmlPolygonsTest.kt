package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class WordInlineVmlPolygonsTest {
    private val context = GenerationContext()

    private fun picture(path: String = "m0,0l100,0,100,100,0,100xm30,30l30,70,70,70,70,30xe",
                        left: Int = 80, solid: String = "solid", inspect: Boolean = false,
                        edit: (String) -> String = { it }) =
        WordInlineVmlPolygons(context).read(ConversionXml(context).read(
            edit("""<w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:v="urn:schemas-microsoft-com:vml">
            <v:group coordorigin="0,0" coordsize="100,100"
                style="width:42.55pt;height:42.55pt;mso-position-horizontal-relative:char;mso-position-vertical-relative:line">
              <v:shape coordorigin="0,0" coordsize="100,100" style="position:absolute;left:0;top:0;width:100;height:100"
                 path="$path" filled="true" stroked="false" fillcolor="#be1b34">
                <v:path arrowok="t"/><v:fill type="$solid"/>
              </v:shape>
              <v:shape coordorigin="0,0" coordsize="10,10" style="position:absolute;left:$left;top:5;width:10;height:10"
                 path="m0,0l10,0,10,10,0,10xe" filled="true" stroked="false" fillcolor="#214f86">
                <v:path arrowok="t"/><v:fill type="solid"/>
              </v:shape>
            </v:group>
            </w:pict>""").toByteArray(),
        ), inspect) { _, reason -> throw IllegalArgumentException(reason) }

    @Test
    fun `closed contours preserve holes and transformed shapes keep their own paint`() {
        val picture = picture()
        assertEquals(42.55f, picture.width)
        assertEquals(42.55f, picture.height)
        val image = ImageIO.read(ByteArrayInputStream(picture.bytes()))
        assertEquals(Color(0xbe1b34).rgb, image.getRGB(image.width / 10, image.height / 10))
        assertEquals(0, image.getRGB(image.width / 2, image.height / 2) ushr 24)
        assertEquals(Color(0x214f86).rgb, image.getRGB(image.width * 85 / 100, image.height / 10))
        val inspection = ImageIO.read(ByteArrayInputStream(picture(inspect = true).bytes()))
        assertEquals(1, inspection.width)
        assertEquals(1, inspection.height)
    }

    @Test
    fun `unqualified paint path commands and shapes outside the view box are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { picture(solid = "gradient") }
        assertThrows(IllegalArgumentException::class.java) { picture(left = 95) }
        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0c15,15,20,20,100,100xe") }
        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0l20,30,101,100xe", inspect = true) }
    }

    @Test
    fun `inline VML polygons reject active paint styling and malformed coordinate systems`() {
        val replacements = listOf(
            """coordorigin="0,0"""" to """coordorigin="x,0"""",
            """coordsize="100,100"""" to """coordsize="0,100"""",
            """coordsize="100,100"""" to """coordsize="100,100,100"""",
            "width:42.55pt" to "width:0pt",
            "height:42.55pt" to "height:8000pt",
            "width:42.55pt" to "width:forty",
            "width:42.55pt" to "width:42.55pt;width:42.55pt",
            "width:42.55pt" to "width:42.55pt;rotation:60",
            "mso-position-horizontal-relative:char" to "mso-position-horizontal-relative:page",
            "mso-position-vertical-relative:line" to "mso-position-vertical-relative:page",
            "<v:group " to """<v:group id="alias" """,
            "position:absolute;left:0" to "position:fixed;left:0",
            ";left:0" to ";left:-1",
            ";top:0" to ";top:-1",
            ";width:100" to ";width:0",
            ";height:100" to ";height:101",
            """filled="true"""" to """filled="false"""",
            """stroked="false"""" to """stroked="true"""",
            """fillcolor="#be1b34"""" to """fillcolor="buttonText"""",
            """<v:path arrowok="t"/>""" to """<v:path arrowok="f"/>""",
            """<v:fill type="solid"/>""" to """<v:fill type="solid" opacity="10%"/>""",
            "<v:shape " to """<v:shape active="1" """,
            "</v:shape>" to "<v:shadow/></v:shape>",
        )
        for ((original, replacement) in replacements) {
            assertThrows(IllegalArgumentException::class.java, {
                picture(inspect = true) { it.replaceFirst(original, replacement) }
            }, replacement)
        }
    }

    @Test
    fun `page relative header artwork preserves open filled contours and internal raster order`() {
        val xml = """
            <w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <v:group coordorigin="0,0" coordsize="600,70"
                  style="position:absolute;margin-left:0pt;margin-top:0pt;width:600pt;height:70pt;
                  mso-position-horizontal-relative:page;mso-position-vertical-relative:page;z-index:-10">
                <v:rect style="position:absolute;left:0;top:0;width:600;height:70" filled="true" stroked="false" fillcolor="#ab0029">
                  <v:fill type="solid"/>
                </v:rect>
                <v:shape coordorigin="0,0" coordsize="100,40" style="position:absolute;left:20;top:10;width:100;height:40"
                    path="m0,0l100,0,100,40,0,40m30,10l30,30,70,30,70,10e" filled="true" stroked="false" fillcolor="#ffffff">
                  <v:path arrowok="t"/><v:fill type="solid"/>
                </v:shape>
                <v:shape style="position:absolute;left:100;top:15;width:12;height:12" type="#_x0000_t75" stroked="false">
                  <v:imagedata r:id="sample"/>
                </v:shape>
                <w10:wrap type="none"/>
              </v:group>
            </w:pict>
        """.trimIndent()
        val badge = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, Color.BLUE.rgb) }
        val png = ByteArrayOutputStream().also { ImageIO.write(badge, "png", it) }.toByteArray()
        fun render(data: ByteArray?, source: String = xml) = WordInlineVmlPolygons(context).readHeader(
            ConversionXml(context).read(source.toByteArray()), PdfPage(600f, 840f, PdfMargins(80f, 55f, 42f, 55f)),
            false, { id -> data.takeIf { id == "sample" } }
        ) { _, reason -> throw IllegalArgumentException(reason) }

        val (background, overlay) = render(png).images
        assertEquals(600f, background.image.width)
        val raster = ImageIO.read(ByteArrayInputStream(background.image.bytes()))
        assertEquals(Color.WHITE.rgb, raster.getRGB(25 * 6, 20 * 6))
        assertEquals(Color(0xab0029).rgb, raster.getRGB(65 * 6, 25 * 6))
        assertEquals(100f, overlay.left)
        assertEquals(15f, overlay.top)
        assertEquals(PdfDrawingLayer.BACKGROUND, overlay.drawingOrder?.layer)
        assertEquals(requireNotNull(background.drawingOrder).stackingOrder + 1, overlay.drawingOrder?.stackingOrder)
        assertThrows(IllegalArgumentException::class.java) { render(null) }
        assertThrows(IllegalArgumentException::class.java) { render(png, xml.replace("height:70pt", "height:90pt")) }

        val reader = WordInlineVmlPolygons(context)
        val shared = ConversionXml(context).read(xml.toByteArray())
        val page = PdfPage(600f, 840f, PdfMargins(80f, 55f, 42f, 55f))
        fun sharedHeader(current: PdfPage) = reader.readHeader(shared, current, false, { png }) { _, reason ->
            throw IllegalArgumentException(reason)
        }
        val first = sharedHeader(page)
        assertSame(first, sharedHeader(page))
        assertThrows(IllegalArgumentException::class.java) {
            sharedHeader(page.copy(margins = page.margins.copy(top = 60f)))
        }

        val edge = """<v:line style="position:absolute" from="600,0" to="600,69" stroked="true"
            strokeweight=".000001pt" strokecolor="#ab0029"><v:stroke dashstyle="solid"/></v:line>"""
        val finalShape = """<v:shape coordorigin="0,0" coordsize="30,15"
            style="position:absolute;left:200;top:10;width:30;height:15"
            path="m0,0l30,0,30,15,0,15e" filled="true" stroked="false" fillcolor="#ffeeaa">
              <v:path arrowok="t"/><v:fill type="solid"/></v:shape>"""
        val interleaved = xml.replace("<v:rect", "$edge<v:rect").replace("<w10:wrap", "$finalShape<w10:wrap")
        val variant = render(png, interleaved)
        assertEquals(.14f, variant.edge?.stroke?.width)
        assertEquals(69f, variant.edge?.toY)
        assertThrows(IllegalArgumentException::class.java) {
            render(png, interleaved.replace("left:200", "left:105"))
        }
        fun inspect(source: String, data: ByteArray? = png) = WordInlineVmlPolygons(context).readHeader(
            ConversionXml(context).read(source.toByteArray()), page, true, { data },
        ) { _, reason -> throw IllegalArgumentException(reason) }
        val fullEdge = inspect(interleaved.replace("""to="600,69"""", """to="600,70""""))
        assertEquals(70f, fullEdge.edge?.toY)
        assertThrows(IllegalArgumentException::class.java) { inspect(xml, byteArrayOf(1, 2, 3)) }
        val invalidGroups = listOf(
            "margin-left:0pt" to "margin-left:1pt",
            "margin-top:0pt" to "margin-top:1pt",
            "width:600pt" to "width:599pt",
            "height:70pt" to "height:70",
            "z-index:-10" to "z-index:0",
            "z-index:-10" to "z-index:-134217729",
            """type="none"""" to """type="square"""",
            """<w10:wrap type="none"/>""" to """<w10:wrap type="none"><w10:style/></w10:wrap>""",
            """fillcolor="#ab0029"""" to """fillcolor="windowText"""",
            """<v:rect """ to """<v:rect active="1" """,
            """width:600;height:70""" to """width:599;height:70""",
            """width:600;height:70""" to """width:600;height:69""",
            """type="#_x0000_t75"""" to """type="#_x0000_t202"""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:target="sample"/>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample">unexpected</v:imagedata>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample" r:state="1"/>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample"><v:shadow/></v:imagedata>""",
        )
        for ((original, replacement) in invalidGroups) {
            assertThrows(IllegalArgumentException::class.java, {
                inspect(xml.replaceFirst(original, replacement))
            }, replacement)
        }
        for ((original, replacement) in listOf(
            """from="600,0"""" to """from="590,0"""",
            """to="600,69"""" to """to="599,69"""",
            """strokeweight=".000001pt"""" to """strokeweight="1pt"""",
            """strokecolor="#ab0029"""" to """strokecolor="#aaaaaa"""",
            """dashstyle="solid"""" to """dashstyle="dash"""",
        )) {
            assertThrows(IllegalArgumentException::class.java, {
                inspect(interleaved.replaceFirst(original, replacement))
            }, replacement)
        }
    }
}
