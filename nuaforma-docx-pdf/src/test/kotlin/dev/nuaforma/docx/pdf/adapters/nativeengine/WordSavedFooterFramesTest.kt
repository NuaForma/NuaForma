package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordSavedFooterFramesTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val footerPath = "word/footer1.xml"

    private fun parts(top: String = "807pt", target: String = "Footer", path: String = footerPath,
        shapePath: String = "m,l,21600r21600,l21600,xe", edit: (String) -> String = { it }): Map<String, XmlElement> {
        val footer = xml.read(edit("""
            <w:ftr xmlns:w="$word" xmlns:v="urn:schemas-microsoft-com:vml"
                xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:w10="urn:schemas-microsoft-com:office:word"
                xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
              <w:p><w:r><w:pict w14:anchorId="AB123456">
                <v:shapetype id="_x0000_t202" coordsize="21600,21600" o:spt="202" path="$shapePath">
                  <v:stroke joinstyle="miter"/><v:path gradientshapeok="t" o:connecttype="rect"/>
                </v:shapetype>
                <v:shape id="Footer" type="#_x0000_t202" filled="f" stroked="f" o:allowincell="f"
                    style="position:absolute;margin-left:0;margin-top:$top;width:595.3pt;height:19.9pt;z-index:251657216;mso-position-horizontal-relative:page;mso-position-vertical-relative:page;v-text-anchor:bottom">
                  <v:textbox style="mso-next-textbox:#$target" inset=",0,,0"><w:txbxContent>
                    <w:p><w:r><w:t>VISIBLE_FOOTER</w:t></w:r></w:p>
                  </w:txbxContent></v:textbox>
                  <w10:wrap anchorx="page" anchory="page"/>
                </v:shape>
              </w:pict></w:r></w:p>
            </w:ftr>
            """.trimIndent()).toByteArray())
        val main = xml.read("""<w:document xmlns:w="$word"><w:body><w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
            <w:pgMar w:bottom="1440"/></w:sectPr></w:body></w:document>""".trimIndent().toByteArray())
        val settings = xml.read("""<w:settings xmlns:w="$word"><w:compat><w:doNotSuppressIndentation/></w:compat></w:settings>""".toByteArray())
        return mapOf(path to footer, "word/document.xml" to main, "word/settings.xml" to settings)
    }

    private fun checkWrapSetting(parts: Map<String, XmlElement>) = WordSettingsMetadata(context).normalize(parts) { part, _ ->
        throw NativeDocxReadException("An active compatibility setting requires qualification", part)
    }

    @Test fun `canonical footer frame retains text padding and layer without affecting body wrapping`() {
        val source = parts()
        assertThrows(NativeDocxReadException::class.java) { checkWrapSetting(source) }
        val fresh = parts()
        val decoded = WordSavedFooterFrames(context).normalize(fresh).entries.single()
        assertEquals(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 251657216), decoded.value)
        val frame = decoded.key.elements().single()
        assertEquals("rect", frame.name.localPart)
        val box = frame.elements().single()
        assertEquals("7.2pt,0pt,7.2pt,0pt", box.attribute("", "inset"))
        assertEquals("VISIBLE_FOOTER", (box.descendants().single { it.name.localPart == "t" }.children.single() as XmlText).text)
        assertDoesNotThrow { checkWrapSetting(fresh) }
    }

    @Test fun `frames intruding into body or pointing to another frame are retained for diagnosis`() {
        for (invalid in listOf(parts(top = "740pt"), parts(target = "Other"), parts(path = "word/header1.xml"),
            parts(shapePath = "m,0,l,10000,10000,e"))) {
            assertTrue(WordSavedFooterFrames(context).normalize(invalid).isEmpty())
            assertThrows(NativeDocxReadException::class.java) { checkWrapSetting(invalid) }
        }
    }

    @Test fun `footer frame normalization retains active shapes and invalid drawing metadata for diagnosis`() {
        val variants = listOf(
            """w14:anchorId="AB123456"""" to """w14:anchorId="INVALID"""",
            "<w:pict " to """<w:pict w:extra="1" """,
            "<v:shapetype " to """<v:shapetype mode="1" """,
            """o:spt="202"""" to """o:spt="201"""",
            """joinstyle="miter"""" to """joinstyle="round"""",
            """o:connecttype="rect"""" to """o:connecttype="custom"""",
            """id="Footer"""" to """id="invalid id"""",
            """type="#_x0000_t202"""" to """type="#_x0000_t75"""",
            """filled="f"""" to """filled="t"""",
            """stroked="f"""" to """stroked="t"""",
            """o:allowincell="f"""" to """o:allowincell="t"""",
            "<v:shape " to """<v:shape unsupported="1" """,
            "<v:shape " to """<v:shape o:spid="invalid id" """,
            "<v:shape " to """<v:shape alt="${"a".repeat(2049)}" """,
            "position:absolute" to "position:relative",
            "margin-left:0" to "margin-left:1pt",
            "margin-top:807pt" to "margin-top:thirty",
            "width:595.3pt" to "width:600pt",
            "width:595.3pt" to "width:.5pt",
            "height:19.9pt" to "height:99pt",
            "z-index:251657216" to "z-index:-1",
            "v-text-anchor:bottom" to "v-text-anchor:top",
            "mso-position-vertical-relative:page" to "mso-position-vertical-relative:line",
            "mso-position-horizontal-relative:page" to "mso-position-horizontal-relative:column",
            "width:595.3pt" to "width:595.3pt;width:595.3pt",
            """inset=",0,,0"""" to """inset="1,0,1,0"""",
            "<v:textbox " to """<v:textbox own="1" """,
            "<w:txbxContent>" to "<w:drawing/><w:txbxContent>",
            """anchory="page"""" to """anchory="margin"""",
            "</v:shape>" to "<v:fill/></v:shape>",
        )
        for ((original, replacement) in variants) {
            val source = parts { it.replaceFirst(original, replacement) }
            val picture = source.getValue(footerPath).descendants().single { it.name.localPart == "pict" }
            val originalElements = picture.elements().toList()
            assertTrue(WordSavedFooterFrames(context).normalize(source).isEmpty(), replacement)
            assertEquals(originalElements, picture.elements(), replacement)
        }
    }

    @Test fun `ordinary unwrapped footer frames retain physical offsets and negative stacking order`() {
        fun frame(left: String, top: String, stack: Int) = """
            <w:r><w:pict><v:shape type="#_x0000_t202" filled="false" stroked="false"
                style="position:absolute;margin-left:$left;margin-top:$top;width:100pt;height:16pt;
                mso-position-horizontal-relative:page;mso-position-vertical-relative:page;z-index:$stack">
              <v:textbox inset="0,0,0,0"><w:txbxContent><w:p><w:r><w:t>Footer</w:t></w:r></w:p></w:txbxContent></v:textbox>
              <w10:wrap type="none"/></v:shape></w:pict></w:r>"""
        fun band(kind: String, frames: String) = xml.read("""
            <w:$kind xmlns:w="$word" xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <w:p>$frames</w:p>
            </w:$kind>""".trimIndent().toByteArray())
        fun footer(left: String, top: String) = band("ftr", frame("350pt", "798pt", -6040) + frame(left, top, -6016))

        val source = parts()
        val normalized = WordSavedFooterFrames(context).normalize(source + (footerPath to footer("58pt", "800pt")))
        assertEquals(listOf(2_147_477_608L, 2_147_477_632L), normalized.values.map { it.stackingOrder })
        assertTrue(normalized.values.all { it.layer == PdfDrawingLayer.BACKGROUND })
        val frames = normalized.keys.map { it.elements().single() }
        assertTrue(frames.all { it.elements().single().attribute("", "inset") == "0pt,0pt,0pt,0pt" })
        assertTrue(frames.last().attribute("", "style")!!.contains("margin-left:58pt"))

        assertTrue(WordSavedFooterFrames(context).normalize(source + (footerPath to footer("360pt", "800pt"))).isEmpty())
        assertTrue(WordSavedFooterFrames(context).normalize(source + (footerPath to footer("58pt", "740pt"))).isEmpty())
        val header = WordSavedFooterFrames(context).normalize(parts() + ("word/header1.xml" to band("hdr", frame("350pt", "33pt", -6112))))
        val headerOrder = header.entries.single { it.value.layer == PdfDrawingLayer.BACKGROUND }.value
        assertEquals(WordInlineVmlPolygons.headerOrder(-6112), headerOrder)
    }

    @Test fun `unwrapped bands only normalize bounded transparent frames with no secondary content`() {
        val source = """
            <w:ftr xmlns:w="$word" xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <w:p><w:r><w:pict><v:shape type="#_x0000_t202" filled="false" stroked="false"
                  style="position:absolute;margin-left:100pt;margin-top:806pt;width:72pt;height:16pt;
                  mso-position-horizontal-relative:page;mso-position-vertical-relative:page;z-index:-10">
                <v:textbox inset="0,0,0,0"><w:txbxContent><w:p><w:r><w:t>Caption</w:t></w:r></w:p></w:txbxContent></v:textbox>
                <w10:wrap type="none"/></v:shape></w:pict></w:r></w:p>
            </w:ftr>
        """.trimIndent()
        fun normalize(text: String) = WordSavedFooterFrames(context).normalize(parts() + (footerPath to xml.read(text.toByteArray())))
        val accepted = normalize(source.replace("""filled="false"""", """filled="f""""))
        assertEquals(PdfDrawingLayer.BACKGROUND, accepted.values.single().layer)
        val invalid = listOf(
            "<w:pict>" to """<w:pict w:metadata="1">""",
            "<w:pict>" to "<w:pict>unexpected",
            "<v:shape " to "<v:rect ",
            "<v:shape " to """<v:shape extra="1" """,
            """type="#_x0000_t202"""" to """type="#_x0000_t75"""",
            """filled="false"""" to """filled="true"""",
            """stroked="false"""" to """stroked="true"""",
            "position:absolute" to "position:relative",
            "margin-left:100pt" to "margin-left:-1pt",
            "margin-left:100pt" to "margin-left:700pt",
            "margin-top:806pt" to "margin-top:unknown",
            "width:72pt" to "width:NaNpt",
            "width:72pt" to "width:0pt",
            "height:16pt" to "height:0pt",
            "height:16pt" to "height:60pt",
            "z-index:-10" to "z-index:0",
            "z-index:-10" to "z-index:invalid",
            "mso-position-horizontal-relative:page" to "mso-position-horizontal-relative:column",
            "mso-position-vertical-relative:page" to "mso-position-vertical-relative:paragraph",
            """inset="0,0,0,0"""" to """inset="0,2,0,0"""",
            "<w:txbxContent>" to "<w:other/><w:txbxContent>",
            """<w10:wrap type="none"/>""" to """<w10:wrap type="through"/>""",
            """<w10:wrap type="none"/>""" to """<w10:wrap type="none">unexpected</w10:wrap>""",
        )
        for ((original, replacement) in invalid) {
            val edited = if (original == "<v:shape " && replacement == "<v:rect ")
                source.replace(original, replacement).replace("</v:shape>", "</v:rect>")
            else source.replaceFirst(original, replacement)
            assertTrue(normalize(edited).isEmpty(), replacement)
        }
    }
}
