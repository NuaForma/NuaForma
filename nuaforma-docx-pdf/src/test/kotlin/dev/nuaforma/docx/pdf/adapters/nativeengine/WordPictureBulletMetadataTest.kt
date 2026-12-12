package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordPictureBulletMetadataTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val r = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val packageRelationships = "http://schemas.openxmlformats.org/package/2006/relationships"
    private val relsPart = "word/_rels/numbering.xml.rels"
    private val numberingPart = "word/numbering.xml"
    private val imagePart = "word/media/bullet.png"
    private val png = java.util.Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2ioAAAAASUVORK5CYII=",
    )

    private val source = """<w:numbering xmlns:w="$w" xmlns:r="$r" xmlns:v="urn:schemas-microsoft-com:vml"
        xmlns:o="urn:schemas-microsoft-com:office:office">
        <w:numPicBullet w:numPicBulletId="20"><w:pict><v:shape id="_x0000_i1025" type="#_x0000_t75"
        style="width:21.6pt;height:21.6pt;visibility:visible;mso-wrap-style:square" o:bullet="t">
        <v:imagedata r:id="rId1" o:title=""/><o:lock v:ext="edit" aspectratio="t"/>
        </v:shape></w:pict></w:numPicBullet>
        <w:abstractNum w:abstractNumId="20"><w:lvl w:ilvl="0"><w:start w:val="1"/>
        <w:numFmt w:val="bullet"/><w:lvlText w:val="•"/><w:lvlPicBulletId w:val="20"/>
        </w:lvl></w:abstractNum><w:num w:numId="20"><w:abstractNumId w:val="20"/></w:num></w:numbering>"""

    private val relation = """<Relationship Id="rId1" Type="$r/image" Target="media/bullet.png"/>"""

    private fun normalize(definition: String = source, links: String? = relation, image: ByteArray = png): XmlElement {
        val numbering = xml.read(definition.toByteArray())
        val roots = mutableMapOf(numberingPart to numbering)
        if (links != null) roots[relsPart] = xml.read("""<Relationships xmlns="$packageRelationships">$links</Relationships>""".toByteArray())
        WordPictureBulletMetadata(context).normalize(roots,
            mapOf(imagePart to image)) { part, _, message -> throw IllegalArgumentException("$part $message") }
        return numbering
    }

    @Test
    fun `unused picture bullet metadata is retained only as a bounded numbering reference`() {
        val numbering = normalize()
        assertEquals(listOf("abstractNum", "num"), numbering.elements().map { it.name.localPart })
        val unused = xml.read("""<w:body xmlns:w="$w"><w:p/></w:body>""".toByteArray())
        assertNotNull(NativeDocxNumbering(numbering, unused) { emptyList() })
        val active = xml.read("""<w:body xmlns:w="$w"><w:p><w:pPr><w:numPr><w:numId w:val="20"/>
            </w:numPr></w:pPr></w:p></w:body>""".toByteArray())
        val failure = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(numbering, active) { emptyList() }
        }
        assertEquals("Visible picture bullets are outside the qualified profile", failure.message)
    }

    @Test
    fun `an unused image-free placeholder keeps its reference without requiring media`() {
        val empty = source.replace(Regex("<v:imagedata[^>]*/><o:lock[^>]*/>"), "")
            .replace("width:21.6pt;height:21.6pt;visibility:visible;mso-wrap-style:square", "width:3in;height:3in")
        val numbering = normalize(empty, links = null)
        val unused = xml.read("""<w:body xmlns:w="$w"><w:p/></w:body>""".toByteArray())
        assertNotNull(NativeDocxNumbering(numbering, unused) { emptyList() })
        val active = xml.read("""<w:body xmlns:w="$w"><w:p><w:pPr><w:numPr><w:numId w:val="20"/>
            </w:numPr></w:pPr></w:p></w:body>""".toByteArray())
        val unsupported = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(numbering, active) { emptyList() }
        }
        assertEquals("Visible picture bullets are outside the qualified profile", unsupported.message)
        for (invalid in listOf(empty.replace("</v:shape>", "<v:textbox/></v:shape>"), empty.replace("height:3in", "height:999in"), source)) {
            assertThrows(IllegalArgumentException::class.java) { normalize(invalid, links = null) }
        }
    }

    @Test
    fun `an active square bitmap preserves its measured list geometry`() {
        val image = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAYAAAAGCAYAAADgzO9IAAAAFUlEQVR4nGPUbrD4z4AFMGETpJcEABjGAe5vLJIJAAAAAElFTkSuQmCC",
        )
        val numbering = xml.read(source.replace("21.6pt", "4.5pt").toByteArray())
        val links = xml.read("""<Relationships xmlns="$packageRelationships">$relation</Relationships>""".toByteArray())
        val bitmaps = WordPictureBulletMetadata(context).normalize(mapOf(numberingPart to numbering, relsPart to links),
            mapOf(imagePart to image)) { _, _, message -> error(message) }
        val bitmap = bitmaps.getValue(20)
        val marker = wordBulletImage(bitmap, 4.5f) { error(it) }
        assertEquals(2.5f, marker.width, .001f)
        assertEquals(2.5f, marker.height, .001f)
        val active = xml.read("""<w:body xmlns:w="$w"><w:p><w:pPr><w:numPr><w:numId w:val="20"/></w:numPr></w:pPr>
            <w:r><w:t>Item</w:t></w:r></w:p></w:body>""".toByteArray())
        val resolved = NativeDocxNumbering(numbering, active, pictureBullets = bitmaps.keys) { emptyList() }
        assertEquals("\u2022", resolved.entry(active.elements().single())?.value?.text)
        val nonSquare = image.copyOf().apply { this[23] = 7 }
        assertThrows(IllegalArgumentException::class.java) {
            wordBulletImage(WordPictureBulletMetadata.Bitmap(nonSquare, 4.5f, 4.5f), 4.5f) { throw IllegalArgumentException(it) }
        }
    }

    @Test
    fun `external duplicate missing or malformed image relationships fail before use`() {
        for (links in listOf(relation + relation, relation.replace("bullet.png", "missing.png"),
            relation.replace("/image", "/hyperlink"),
            relation.replace("media/bullet.png", "https://example.invalid/picture.png")
                .replace("/>", " TargetMode=\"External\"/>"))) {
            assertThrows(IllegalArgumentException::class.java) { normalize(links = links) }
        }
        assertThrows(IllegalArgumentException::class.java) { normalize(image = ByteArray(8)) }
        assertThrows(IllegalArgumentException::class.java) {
            normalize(definition = source.replace("lvlPicBulletId w:val=\"20\"", "lvlPicBulletId w:val=\"99\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalize(definition = source.replace("<v:imagedata", "<v:textbox/><v:imagedata"))
        }
    }
}
