package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordPictureDuotone
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordThemeColors
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfColor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class NativePictureDuotoneTest {
    private val context = GenerationContext()
    private val ns = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private fun xml(body: String): XmlElement = ConversionXml(context).read(body.encodeToByteArray())
    private val theme = WordThemeColors(xml("""<a:theme xmlns:a="$ns"><a:themeElements><a:clrScheme>
        <a:dk2><a:srgbClr val="44546A"/></a:dk2></a:clrScheme></a:themeElements></a:theme>"""), ::reject)

    @Test
    fun `duotone uses luminance for interpolation and preserves source opacity`() {
        val effect = requireNotNull(read("""<a:duotone><a:srgbClr val="000000"/><a:srgbClr val="FF0000"/></a:duotone>"""))
        val colors = intArrayOf(0xff000000.toInt(), 0xffffffff.toInt(), 0x80ff0000.toInt(), 0xff00ff00.toInt(), 0x000000ff)
        val image = BufferedImage(colors.size, 1, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, colors.size, 1, colors, 0, colors.size)
        val bytes = ByteArrayOutputStream().also { assertTrue(ImageIO.write(image, "png", it)) }.toByteArray()
        val mapped = ImageIO.read(effect.apply(bytes, context).inputStream())
        assertArrayEquals(intArrayOf(0xff000000.toInt(), 0xffff0000.toInt(), 0x80360000.toInt(),
            0xffb60000.toInt(), 0x00120000), mapped.getRGB(0, 0, colors.size, 1, null, 0, colors.size))
    }

    @Test
    fun `a grayscale picture keeps its source alpha and maps RGB by luminance`() {
        val effect = requireNotNull(read("<a:grayscl/>"))
        val image = BufferedImage(3, 1, BufferedImage.TYPE_INT_ARGB)
        val primaries = intArrayOf(0x80ff0000.toInt(), 0xff00ff00.toInt(), 0x400000ff)
        image.setRGB(0, 0, 3, 1, primaries, 0, 3)
        val bytes = ByteArrayOutputStream().also { assertTrue(ImageIO.write(image, "png", it)) }.toByteArray()
        val mapped = ImageIO.read(effect.apply(bytes, context).inputStream())
        assertArrayEquals(intArrayOf(0x80363636.toInt(), 0xffb6b6b6.toInt(), 0x40121212),
            mapped.getRGB(0, 0, 3, 1, null, 0, 3))
        for (invalid in listOf("""<a:grayscl extra="1"/>""", "<a:grayscl>text</a:grayscl>",
            "<a:grayscl><a:effect/></a:grayscl>", "<a:grayscl/><a:grayscl/>")) {
            assertThrows(IllegalArgumentException::class.java) { read(invalid) }
        }
    }

    @Test
    fun `theme picture tints and saturation transforms follow Word reference endpoints`() {
        fun highlight(transforms: String) = requireNotNull(read(
            """<a:duotone><a:prstClr val="black"/><a:schemeClr val="tx2">$transforms</a:schemeClr></a:duotone>""")).highlight
        assertEquals(PdfColor(68, 84, 106), highlight(""))
        assertEquals(PdfColor(200, 202, 206), highlight("""<a:tint val="45000"/>"""))
        assertEquals(PdfColor(11, 75, 163), highlight("""<a:satMod val="400000"/>"""))
        assertEquals(PdfColor(191, 199, 214), highlight("""<a:tint val="45000"/><a:satMod val="400000"/>"""))
    }

    @Test
    fun `invalid or combined active picture effects reject`() {
        assertNull(read(""))
        val colors = """<a:srgbClr val="000000"/><a:schemeClr val="tx2"/>"""
        for (invalid in listOf(
            "<a:duotone/>", """<a:duotone>$colors</a:duotone><a:grayscl/>""",
            """<a:duotone>$colors<a:srgbClr val="FFFFFF"/></a:duotone>""",
            """<a:duotone><a:srgbClr val="000000"/><a:schemeClr val="tx2"><a:satMod val="400001"/></a:schemeClr></a:duotone>""",
            """<a:duotone><a:srgbClr val="000000"/><a:schemeClr val="tx2"><a:alpha val="2"/></a:schemeClr></a:duotone>"""
        )) assertThrows(IllegalArgumentException::class.java) { read(invalid) }
    }

    @Test
    fun `a duotone only accepts known color models and the supported transform order`() {
        fun duo(first: String, second: String) = "<a:duotone>$first$second</a:duotone>"
        val white = """<a:prstClr val="white"/>"""
        assertEquals(PdfColor(255, 255, 255), requireNotNull(read(duo(white, white))).shadow)
        val second = """<a:srgbClr val="FFFFFF"/>"""
        val invalid = listOf(
            """<a:duotone active="1">$white$second</a:duotone>""",
            "<a:duotone>text$white$second</a:duotone>",
            duo(white, second).repeat(2),
            duo("""<x:prstClr xmlns:x="urn:other" val="white"/>""", second),
            duo("<a:prstClr/>", second),
            duo("""<a:prstClr val="white" extra="1"/>""", second),
            duo("""<a:prstClr val="white">text</a:prstClr>""", second),
            duo("""<a:prstClr val="red"/>""", second),
            duo("""<a:schemeClr val="unknown"/>""", second),
            duo("""<a:sysClr val="window"/>""", second),
            duo("""<a:srgbClr val="invalid"/>""", second),
            duo("""<a:prstClr val="white"><a:satMod val="0"/><a:tint val="0"/></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><x:tint xmlns:x="urn:other" val="0"/></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><a:tint val="0" extra="1"/></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><a:tint val="0"><a:effect/></a:tint></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><a:tint val="0">text</a:tint></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><a:tint val="unknown"/></a:prstClr>""", second),
            duo("""<a:prstClr val="white"><a:tint val="-1"/></a:prstClr>""", second),
        )
        for (markup in invalid) {
            assertThrows(IllegalArgumentException::class.java, { read(markup) }, markup)
        }
    }

    private fun read(effect: String) = WordPictureDuotone.read(xml("""<a:blip xmlns:a="$ns">$effect</a:blip>"""), theme, ::reject)

    private fun reject(node: XmlElement, message: String): Nothing =
        throw IllegalArgumentException("${node.name.localPart}: $message")
}
