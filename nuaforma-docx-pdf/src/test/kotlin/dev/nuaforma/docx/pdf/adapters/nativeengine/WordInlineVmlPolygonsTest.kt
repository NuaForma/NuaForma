package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfImageRun
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPage
import org.junit.jupiter.api.Assertions.assertArrayEquals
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
                        png: (String) -> ByteArray? = { null },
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
        ), inspect, png) { _, reason -> throw IllegalArgumentException(reason) }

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
    fun `relative VML segments and omitted zero coordinates preserve the outlines and holes`() {
        val relative = picture(path = "m,r100,,0,100,-100,0xm30,30r,40,40,0,0,-40xe")
        val mixed = picture(path = "m0,l100,0r0,100l,100xm30,30l30,70r40,,0,-40xe")
        val absolute = picture()
        assertArrayEquals(absolute.bytes(), relative.bytes())
        assertArrayEquals(absolute.bytes(), mixed.bytes())

        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0r-1,,100,100,0,-50xe") }
        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0r100,0,0xe", inspect = true) }
    }

    @Test
    fun `a terminated VML fill starts a fresh path with independent winding`() {
        val combined = picture(path = "m0,0l100,0,100,100,0,100xm30,30l30,70,70,70,70,30xe")
        val separate = picture(path = "m0,0l100,0,100,100,0,100xem30,30l30,70,70,70,70,30xe")
        fun center(imageBytes: ByteArray): Int {
            val raster = ImageIO.read(ByteArrayInputStream(imageBytes))
            return raster.getRGB(raster.width / 2, raster.height / 2)
        }
        assertEquals(0, center(combined.bytes()) ushr 24)
        assertEquals(Color(0xbe1b34).rgb, center(separate.bytes()))
        assertThrows(IllegalArgumentException::class.java) {
            picture(path = "m0,0l100,0,100,100,0,100em30,30l30,70,70,70,70,30xe")
        }
    }

    @Test
    fun `a local high-resolution VML view box preserves the physical picture bounds and defaults to zero origin`() {
        val absolute = picture()
        val highResolution = "m,r1000000,,0,1000000,-1000000,0xm300000,300000r,400000,400000,0,0,-400000xe"
        val explicit = picture(path = highResolution) {
            it.replace("<v:shape coordorigin=\"0,0\" coordsize=\"100,100\"", "<v:shape coordorigin=\"0,0\" coordsize=\"1000000,1000000\"")
        }
        val implicit = picture(path = highResolution) {
            it.replace("<v:shape coordorigin=\"0,0\" coordsize=\"100,100\"", "<v:shape coordsize=\"1000000,1000000\"")
        }
        assertEquals(absolute.width, implicit.width)
        assertEquals(absolute.height, implicit.height)
        assertArrayEquals(absolute.bytes(), explicit.bytes())
        assertArrayEquals(absolute.bytes(), implicit.bytes())
        assertThrows(IllegalArgumentException::class.java) {
            picture(path = highResolution) {
                it.replace("<v:shape coordorigin=\"0,0\" coordsize=\"100,100\"", "<v:shape coordsize=\"2160001,1000000\"")
            }
        }
    }

    @Test
    fun `a bounded internal PNG paints over an inline VML polygon`() {
        val source = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB)
        val graphics = source.createGraphics()
        try {
            graphics.color = Color(0x1bd487)
            graphics.fillRect(0, 0, 4, 4)
        } finally {
            graphics.dispose()
        }
        val png = ByteArrayOutputStream().also { ImageIO.write(source, "PNG", it) }.toByteArray()
        val type = """
            <v:shapetype id="_x0000_t75" coordsize="21600,21600" o:spt="75" o:preferrelative="t"
                path="m@4@5l@4@11@9@11@9@5xe" filled="f" stroked="f">
              <v:stroke joinstyle="miter"/>
              <v:formulas><v:f eqn="if lineDrawn pixelLineWidth 0"/><v:f eqn="sum @0 1 0"/><v:f eqn="sum 0 0 @1"/>
                <v:f eqn="prod @2 1 2"/><v:f eqn="prod @3 21600 pixelWidth"/><v:f eqn="prod @3 21600 pixelHeight"/>
                <v:f eqn="sum @0 0 1"/><v:f eqn="prod @6 1 2"/><v:f eqn="prod @7 21600 pixelWidth"/>
                <v:f eqn="sum @8 21600 0"/><v:f eqn="prod @7 21600 pixelHeight"/><v:f eqn="sum @10 21600 0"/></v:formulas>
              <v:path o:extrusionok="f" gradientshapeok="t" o:connecttype="rect"/><o:lock v:ext="edit" aspectratio="t"/>
            </v:shapetype>
            <v:shape type="#_x0000_t75" style="position:absolute;left:40;top:40;width:20;height:20;visibility:visible;mso-wrap-style:square">
              <v:imagedata r:id="rIdImage"/>
            </v:shape><w10:anchorlock/>
        """
        fun mixed(sourceType: String, edit: (String) -> String = { it }, images: (String) -> ByteArray?) = picture(png = images) {
            edit(it.replace("<v:group ", """<v:group xmlns:o="urn:schemas-microsoft-com:office:office"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                xmlns:w10="urn:schemas-microsoft-com:office:word" """)
                .replace("</v:group>", "$sourceType</v:group>"))
        }
        val result = mixed(type) { id -> png.takeIf { id == "rIdImage" } }
        val serialized = mixed(type.replace("o:spt=\"75\"", "o:spt=\"75.0\"")) { id -> png.takeIf { id == "rIdImage" } }
        assertArrayEquals(result.bytes(), serialized.bytes())
        val raster = ImageIO.read(ByteArrayInputStream(result.bytes()))
        assertEquals(Color(0x1bd487).rgb, raster.getRGB(raster.width / 2, raster.height / 2))
        assertEquals(Color(0xbe1b34).rgb, raster.getRGB(raster.width / 10, raster.height / 10))
        val saved = mixed(type, { xml ->
            xml.replace("coordorigin=\"0,0\"", "")
                .replace("filled=\"true\"", "")
                .replace("<v:fill type=\"solid\"/>", "")
                .replace("style=\"width:42.55pt", """alt="Sample artwork" o:gfxdata="UEsDBBQAAAAIAAAAAAAAAAAAAAAAAAAAAA==" style="width:42.55pt""")
        }) { png }
        assertArrayEquals(result.bytes(), saved.bytes())
        val titled = mixed(type.replace("<v:imagedata ", """<v:imagedata o:title="Artwork" """)) { png }
        assertArrayEquals(result.bytes(), titled.bytes())
        val outlined = mixed(type, { xml ->
            xml.replace("m0,0l100,0,100,100,0,100xm30,30l30,70,70,70,70,30xe", "m10,10l90,10,90,90,10,90xe")
                .replace("""filled="true" stroked="false" fillcolor="#be1b34"""",
                    """filled="f" strokecolor="#be1b34" strokeweight="2pt"""")
                .replaceFirst("<v:fill type=\"solid\"/>", "")
        }) { png }
        val outline = ImageIO.read(ByteArrayInputStream(outlined.bytes()))
        assertEquals(Color(0xbe1b34).rgb, outline.getRGB(outline.width / 10, outline.height / 4))
        assertEquals(0, outline.getRGB(outline.width / 4, outline.height / 4) ushr 24)
        val large = mixed(type, { xml ->
            xml.replace("coordsize=\"100,100\"", "coordsize=\"50000,50000\"")
                .replaceFirst("<v:shape coordorigin=\"0,0\" coordsize=\"50000,50000\"",
                    "<v:shape coordorigin=\"0,0\" coordsize=\"5000000,5000000\"")
                .replace("width:100;height:100", "width:50000;height:50000")
                .replace("left:80;top:5;width:10;height:10", "left:40000;top:2500;width:5000;height:5000")
                .replace("left:40;top:40;width:20;height:20", "left:20000;top:20000;width:10000;height:10000")
                .replace("m0,0l100,0,100,100,0,100xm30,30l30,70,70,70,70,30xe",
                    "m0,0l5000000,0,5000000,5000000,0,5000000xm1500000,1500000l1500000,3500000,3500000,3500000,3500000,1500000xe")
        }) { png }
        assertArrayEquals(result.bytes(), large.bytes())
        assertThrows(IllegalArgumentException::class.java) {
            mixed(type, { it.replace("<v:imagedata ", """<v:imagedata src="https://example.invalid/logo.png" """) }) { png }
        }
        assertThrows(IllegalArgumentException::class.java) { mixed(type) { null } }
        assertThrows(IllegalArgumentException::class.java) { mixed(type.replace("sum @10 21600 0", "val 0")) { png } }
    }

    @Test
    fun `a body VML group keeps a negative paragraph offset and background stacking`() {
        val xml = """
            <w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <v:group coordsize="100,100" style="position:absolute;margin-left:72pt;margin-top:-3pt;width:79.15pt;height:41.3pt;
                  z-index:-305;mso-wrap-distance-left:0;mso-wrap-distance-right:0;mso-position-horizontal-relative:page">
                <v:shape coordsize="100,100" style="position:absolute;width:100;height:100"
                    path="m0,0l100,0,100,100,0,100xe" fillcolor="#be1b34" stroked="f"><v:path arrowok="t"/></v:shape>
                <w10:wrap anchorx="page"/>
              </v:group>
            </w:pict>""".trimIndent()
        fun read(source: String) = WordInlineVmlPolygons(context).readBodyArtwork(
            ConversionXml(context).read(source.toByteArray()), PdfPage(600f, 840f, PdfMargins(72f, 72f, 72f, 72f)),
            inspect = false, standardPictureType = true, png = { null },
        ) { _, reason -> throw IllegalArgumentException(reason) }
        val group = read(xml)
        assertEquals(72f, group.left)
        assertEquals(-3f, group.top)
        assertEquals(PdfBoxAnchor.PARAGRAPH, group.anchor)
        assertEquals(PdfImageWrap.NONE, group.wrap)
        assertEquals(PdfDrawingLayer.BACKGROUND, group.drawingOrder?.layer)
        assertEquals(79.15f, group.image.width)
        val fineGrid = xml.replace("<v:group coordsize=\"100,100\"", "<v:group coordsize=\"10000,10000\"")
            .replace("width:100;height:100", "width:10000;height:10002")
        assertArrayEquals(group.image.bytes(), read(fineGrid).image.bytes())
        assertThrows(IllegalArgumentException::class.java) { read(fineGrid.replace("height:10002", "height:10003")) }
        assertThrows(IllegalArgumentException::class.java) {
            read(xml.replace("""<w10:wrap anchorx="page"/>""", """<w10:wrap type="square" anchorx="page"/>"""))
        }
    }

    @Test
    fun `unqualified paint path commands and shapes outside the view box are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { picture(solid = "gradient") }
        assertThrows(IllegalArgumentException::class.java) { picture(left = 95) }
        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0c15,15,20,20,100,100xe") }
        assertThrows(IllegalArgumentException::class.java) { picture(path = "m0,0l20,30,101,100xe", inspect = true) }
    }

    @Test
    fun `background rectangles retain nested placement and outline order for page and text anchors`() {
        val xml = """
            <w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <v:group coordorigin="10,20" coordsize="100,100"
                style="position:absolute;margin-left:40pt;margin-top:15pt;width:200pt;height:60pt;
                z-index:-10;mso-position-horizontal-relative:page">
                <v:rect style="position:absolute;left:10;top:20;width:50;height:50" fillcolor="#76bac9" stroked="f"/>
                <v:group coordsize="100,100" style="position:absolute;left:60;top:70;width:50;height:50">
                  <v:rect style="position:absolute;left:10;top:10;width:80;height:60" filled="f" strokecolor="#287823" strokeweight="1pt"/>
                </v:group>
                <w10:wrap anchorx="page"/>
              </v:group>
            </w:pict>
        """.trimIndent()
        fun read(source: String) = WordInlineVmlPolygons(context).readBodyRectangles(
            ConversionXml(context).read(source.toByteArray()), PdfPage(600f, 840f, PdfMargins(80f, 55f, 42f, 55f)),
            "owner", "regular"
        ) { _, reason -> throw IllegalArgumentException(reason) }
        for (anchor in listOf(PdfBoxAnchor.PARAGRAPH, PdfBoxAnchor.PAGE)) {
            val source = if (anchor == PdfBoxAnchor.PAGE) xml.replace("horizontal-relative:page", "horizontal-relative:page;mso-position-vertical-relative:page") else xml
            val (fill, stroke) = read(source)
            assertEquals(anchor, fill.anchor)
            assertEquals(anchor, stroke.anchor)
            assertEquals("owner", stroke.anchorParagraphId)
            assertEquals(40f, fill.left, .001f)
            assertEquals(15f, fill.top, .001f)
            assertEquals(PdfColor(118, 186, 201), fill.fill)
            assertEquals(149.5f, stroke.left, .001f)
            assertEquals(47.5f, stroke.top, .001f)
            assertEquals(81f, stroke.width, .001f)
            assertEquals(19f, stroke.height, .001f)
            assertEquals(PdfColor(40, 120, 35), stroke.fill)
            assertEquals(PdfDrawingLayer.BACKGROUND, stroke.drawingOrder?.layer)
            assertEquals(1L, stroke.drawingOrder?.tieBreak)
        }
        assertThrows(IllegalArgumentException::class.java) { read(xml.replace("<w10:wrap", "<w10:wrap type=\"square\"")) }
        assertThrows(IllegalArgumentException::class.java) { read(xml.replace("width:80", "width:95")) }

        val office = """xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml""""
        val editing = """o:gfxdata="UEsDBAAAAAAAAAAAAAAAAAAA" o:spid="_x0000_s1026""""
        val flat = xml.replace(Regex("<v:group coordsize=\"100,100\".*?</v:group>", RegexOption.DOT_MATCHES_ALL),
            """<v:rect style="position:absolute;left:65;top:75;width:35;height:25" filled="f" strokecolor="#287823"/>""")
        val withEditing = flat.replace("<w:pict ", "<w:pict $office ")
            .replaceFirst("<v:group ", """<v:group $editing o:allowincell="f" w14:anchorId="07F9B012" """)
        assertEquals(read(flat).map { it.backgroundPath }, read(withEditing).map { it.backgroundPath })
        assertThrows(IllegalArgumentException::class.java) { read(withEditing.replace("UEsDB", "not-a-zip")) }
        val arrowOption = flat.replace("strokecolor=\"#287823\"/>", "strokecolor=\"#287823\"><v:path arrowok=\"t\"/></v:rect>")
        assertEquals(read(flat).map { it.backgroundPath }, read(arrowOption).map { it.backgroundPath })
        assertThrows(IllegalArgumentException::class.java) {
            read(arrowOption.replace("</v:rect>", "<v:stroke startarrow=\"open\"/></v:rect>"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(xml.replace("<w:pict ", "<w:pict $office ").replaceFirst("<v:group ", "<v:group $editing "))
        }
    }

    @Test
    fun `nested margin-relative rectangles preserve signed coordinates and literal colors`() {
        val xml = """
            <w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
              xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
              <v:group coordorigin="-1330" coordsize="70824,16428" o:spid="_x0000_s1026"
                style="position:absolute;margin-left:-37.9pt;margin-top:-12.55pt;width:557.65pt;height:36.65pt;
                  z-index:-251642880;mso-width-relative:margin;mso-height-relative:margin">
                <v:rect style="position:absolute;left:-1330;width:70824;height:4655;v-text-anchor:middle"
                  fillcolor="white [3212]" stroked="f"/>
                <v:group coordsize="67570,14433" o:spid="_x0000_s1027" o:gfxdata="UEsDBAAAAAAAAAAAAAAAAAAA"
                  style="position:absolute;top:1995;width:67570;height:14433">
                  <v:rect style="position:absolute;width:1993;height:14433" fillcolor="#5caab2 [3209]" stroked="f"/>
                </v:group>
              </v:group>
            </w:pict>
        """.trimIndent()
        fun read(source: String) = WordInlineVmlPolygons(context).readBodyRectangles(
            ConversionXml(context).read(source.toByteArray()), PdfPage(612f, 792f, PdfMargins(72f, 72f, 72f, 72f)),
            "owner", "regular"
        ) { _, reason -> throw IllegalArgumentException(reason) }
        val (white, teal) = read(xml)
        assertEquals(34.1f, white.left, .001f)
        assertEquals(-12.55f, white.top, .001f)
        assertEquals(PdfColor(255, 255, 255), white.fill)
        assertEquals(44.572f, teal.left, .01f)
        assertEquals(-8.1f, teal.top, .01f)
        assertEquals(15.692f, teal.width, .01f)
        assertEquals(PdfColor(92, 170, 178), teal.fill)
        assertEquals(PdfBoxAnchor.PARAGRAPH, teal.anchor)
        assertEquals(PdfDrawingLayer.BACKGROUND, teal.drawingOrder?.layer)
        assertEquals(1L, teal.drawingOrder?.tieBreak)
        assertEquals(read(xml).map { it.backgroundPath }, read(xml.replace("coordorigin=\"-1330", "coordorigin=\"-1330,0")).map { it.backgroundPath })
        val gradient = """<v:fill opacity="19005f" color2="#5caab2 [3209]" o:opacity2="0"
            angle="270" focus="35%" type="gradient"><o:fill v:ext="view" type="gradientUnscaled"/></v:fill>"""
        val withGradient = xml.replace(
            """fillcolor="#5caab2 [3209]" stroked="f"/>""",
            """fillcolor="#5caab2 [3209]" stroked="f">$gradient</v:rect>""",
        )
        val raster = (read(withGradient).last().paragraphs.single().runs.single() as PdfImageRun).image
        val image = ImageIO.read(raster.bytes().inputStream())
        try {
            assertEquals(0, image.getRGB(0, 0) ushr 24)
            assertEquals(74, image.getRGB((image.width * .65).toInt(), 0) ushr 24)
            assertEquals(0, image.getRGB(image.width - 1, 0) ushr 24)
            assertEquals(0x5caab2, image.getRGB((image.width * .65).toInt(), 0) and 0xffffff)
        } finally {
            image.flush()
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(withGradient.replace("""angle="270"""", """angle="90""""))
        }
        for (invalid in listOf(
            xml.replace("UEsDB", "not-a-zip"),
            xml.replace("mso-width-relative:margin", "mso-width-relative:page"),
            xml.replace("width:1993", "width:99999"),
            xml.replace("white [3212]", "window [3212]"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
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
            "</v:group>" to "<v:rect/></v:group>",
            "</v:group>" to "unexpected</v:group>",
            "</v:group>" to ("""<v:shape path="m0,0l1,0,1,1xe"/>""".repeat(7) + "</v:group>"),
            "</w:pict>" to "unexpected</w:pict>",
            "<w:pict " to """<w:pict w:active="1" """,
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
        for (invalid in listOf(
            "", "l0,0,20,20,40,0xe", "m0,0l1,0xe", "m0,0l1,0,2,0,2xe",
            "m0,0l100000,0,1,1xe", "m0,0l100,0,100,101xe",
            "m0,0l1,0,1,1x".repeat(9) + "e",
            "m0,0l" + "1,1,".repeat(257) + "1,1xe",
            "m0,0l1,0,1,1xe" + " ".repeat(4096),
        )) {
            assertThrows(IllegalArgumentException::class.java, { picture(path = invalid, inspect = true) }, invalid.take(60))
        }
    }

    @Test
    fun `page relative header artwork preserves open filled contours and internal raster order`() {
        val xml = """
            <w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:o="urn:schemas-microsoft-com:office:office"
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
        val titled = xml.replace("""<v:imagedata r:id="sample"/>""", """<v:imagedata r:id="sample" o:title="Logo"/>""")
        assertEquals(2, inspect(titled).images.size)
        assertThrows(IllegalArgumentException::class.java) { inspect(titled.replace("Logo", "L".repeat(257))) }
        assertThrows(IllegalArgumentException::class.java) { inspect(titled.replace("Logo", "L&#x9;logo")) }
        fun pngHeader(field: Int, value: Int): ByteArray = ByteArrayOutputStream().also {
            it.write(png.copyOfRange(0, field))
            it.write(byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(), (value ushr 8).toByte(), value.toByte()))
            it.write(png.copyOfRange(field + 4, png.size))
        }.toByteArray()
        for ((field, value) in listOf(8 to 0, 12 to 0, 16 to 0, 16 to 513, 20 to 0, 20 to 513)) {
            assertThrows(IllegalArgumentException::class.java) { inspect(xml, pngHeader(field, value)) }
        }
        val invalidGroups = listOf(
            "margin-left:0pt" to "margin-left:1pt",
            "margin-top:0pt" to "margin-top:1pt",
            "width:600pt" to "width:599pt",
            "height:70pt" to "height:70",
            "height:70pt" to "height:unknownpt",
            "height:70pt" to "height:Infinitypt",
            "height:70pt" to "height:.9pt",
            "z-index:-10" to "z-index:unknown",
            "z-index:-10" to "z-index:0",
            "z-index:-10" to "z-index:-134217729",
            """type="none"""" to """type="square"""",
            """<w10:wrap type="none"/>""" to """<w10:wrap type="none"><w10:style/></w10:wrap>""",
            """<w10:wrap type="none"/>""" to """<w10:wrap type="none">unexpected</w10:wrap>""",
            """<w10:wrap type="none"/>""" to """<w10:other type="none"/>""",
            "mso-position-vertical-relative:page" to "mso-position-vertical-relative:paragraph",
            "mso-position-horizontal-relative:page" to "mso-position-horizontal-relative:column",
            "</w:pict>" to "unexpected</w:pict>",
            "</v:group>" to "unexpected</v:group>",
            "<w:pict " to """<w:pict w:active="1" """,
            """fillcolor="#ab0029"""" to """fillcolor="windowText"""",
            """<v:rect """ to """<v:rect active="1" """,
            "</v:rect>" to "unexpected</v:rect>",
            """<v:fill type="solid"/>""" to """<v:fill type="solid">unexpected</v:fill>""",
            """<v:fill type="solid"/>""" to """<v:fill type="solid"><v:shadow/></v:fill>""",
            """<v:fill type="solid"/>""" to """<v:fill type="gradient"/>""",
            """<v:fill type="solid"/>""" to """<v:stroke/>""",
            """width:600;height:70""" to """width:599;height:70""",
            """width:600;height:70""" to """width:600;height:69""",
            """type="#_x0000_t75"""" to """type="#_x0000_t202"""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:target="sample"/>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample">unexpected</v:imagedata>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample" r:state="1"/>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample"><v:shadow/></v:imagedata>""",
            """<v:imagedata r:id="sample"/>""" to """<v:shadow r:id="sample"/>""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata r:id="sample"/>unexpected""",
            """<v:imagedata r:id="sample"/>""" to """<v:imagedata/>""",
            """stroked="false">""" to """stroked="true">""",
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
            """<v:stroke dashstyle="solid"/>""" to """<v:stroke dashstyle="solid">unexpected</v:stroke>""",
            """<v:stroke dashstyle="solid"/>""" to """<v:stroke dashstyle="solid"><v:shadow/></v:stroke>""",
        )) {
            assertThrows(IllegalArgumentException::class.java, {
                inspect(interleaved.replaceFirst(original, replacement))
            }, replacement)
        }
    }
}
