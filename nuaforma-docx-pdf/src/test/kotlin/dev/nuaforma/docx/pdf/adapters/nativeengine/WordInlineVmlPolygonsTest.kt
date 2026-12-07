package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.awt.Color
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class WordInlineVmlPolygonsTest {
    private val context = GenerationContext()

    private fun picture(path: String = "m0,0l100,0,100,100,0,100xm30,30l30,70,70,70,70,30xe",
                        left: Int = 80, solid: String = "solid", inspect: Boolean = false) =
        WordInlineVmlPolygons(context).read(ConversionXml(context).read(
            """<w:pict xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:v="urn:schemas-microsoft-com:vml">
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
            </w:pict>""".toByteArray(),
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
}
