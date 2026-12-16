package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordInlineContentControlsTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"

    @Test
    fun `combo boxes keep their cached run and reject invalid list and control structures`() {
        val choice = """<w:listItem w:value="A" w:displayText="Label A"/>"""
        val source = """
            <w:sdt><w:sdtPr><w:id w:val="42"/><w:showingPlcHdr w:val="off"/>
                <w:comboBox w:lastValue="A">$choice</w:comboBox></w:sdtPr><w:sdtEndPr/>
                <w:sdtContent><w:r w:rsidR="00AABBCC"><w:t>Saved text</w:t></w:r></w:sdtContent></w:sdt>
        """.trimIndent()
        fun document(control: String) = xml.read("""<w:document xmlns:w="$word" xmlns:w14="$word14"><w:body><w:p>$control</w:p></w:body></w:document>""".toByteArray())
        val root = document(source)
        val saved = root.descendants().single { it.name.localPart == "r" }
        assertTrue(WordInlineContentControls.normalizeSource(root, context))
        assertSame(saved, root.descendants().single { it.name.localPart == "p" }.elements().single())
        val invalid = listOf(
            source.replace("<w:sdtPr>", "<w:sdtPr><w14:checkbox/>"),
            source.replace("<w:sdtPr>", "<w:sdtPr><w:dropDownList/>"),
            source.replace("""<w:id w:val="42"/>""", ""),
            source.replace("""w:val="42"""", """w:val="non-integer""""),
            source.replace("""w:val="off"""", """w:val="invalid""""),
            source.replace("<w:sdtEndPr/>", "<w:sdtEndPr><w:rPr/></w:sdtEndPr>"),
            source.replace("<w:sdtContent>", """<w:sdtContent unexpected="1">"""),
            source.replace("<w:sdtContent>", "<w:sdtContent>Unexpected"),
            source.replace("00AABBCC", "invalid"),
            source.replace("<w:t>Saved text</w:t>", "<w:fldChar/>"),
            source.replace("""w:lastValue="A"""", """w:lastValue="${"a".repeat(1025)}""""),
            source.replace("""w:lastValue="A"""", """w:lastValue="&#x9;""""),
            source.replace("""w:lastValue="A"""", """unexpected="A""""),
            source.replace(choice, ""),
            source.replace(choice, "Unexpected$choice"),
            source.replace(choice, choice.repeat(257)),
            source.replace(choice, """<w:unknown w:value="A"/>"""),
            source.replace(choice, """<w:listItem w:value="A">Unexpected</w:listItem>"""),
            source.replace(choice, """<w:listItem/>"""),
            source.replace(choice, """<w:listItem w:value="A" w:displayText="${"x".repeat(1025)}"/>"""),
        )
        for ((index, control) in invalid.withIndex()) {
            assertNotEquals(source, control)
            val changed = document(control)
            assertFalse(WordInlineContentControls.normalizeSource(changed, context), "Invalid control $index")
            assertTrue(changed.descendants().any { it.name.localPart == "sdt" })
        }
    }

    @Test
    fun `preserve the existing runs and neighboring text of unbound inline controls`() {
        val tag = """<w:tag w:val="editor label"/>"""
        val properties = """<w:sdtPr>$tag<w:id w:val="42"/></w:sdtPr>"""
        val empty = "<w:sdt>$properties<w:sdtEndPr/><w:sdtContent/></w:sdt>"
        fun document(control: String) = xml.read("""
            <w:document xmlns:w="$word"><w:body><w:p>
                <w:r><w:t>Before</w:t></w:r>$control<w:r><w:t>After</w:t></w:r>
            </w:p></w:body></w:document>
        """.trimIndent().toByteArray())

        val saved = """<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve"> Stored </w:t></w:r>
            <w:r><w:t>text</w:t></w:r>"""
        for (contents in listOf("", saved)) for (tagged in listOf(true, false)) {
            val wrapper = if (tagged) empty else empty.replace(tag, "")
            val original = document(wrapper.replace("<w:sdtContent/>", "<w:sdtContent>$contents</w:sdtContent>"))
            val paragraph = original.descendants().single { it.name.localPart == "p" }
            val expected = paragraph.descendants().filter { it.name.localPart == "r" }.toList()
            assertTrue(WordInlineContentControls.normalizeSource(original, context))
            assertEquals(expected.size, paragraph.elements().size)
            for ((before, after) in expected.zip(paragraph.elements())) assertSame(before, after)
        }

        for (invalid in listOf(
            empty.replace("<w:sdtContent/>", "<w:sdtContent><w:r><w:fldChar/></w:r></w:sdtContent>"),
            empty.replace("<w:sdtContent/>", "<w:sdtContent><w:p>$saved</w:p></w:sdtContent>"),
            empty.replace("<w:sdtContent/>", "<w:sdtContent>Raw text</w:sdtContent>"),
            empty.replace(tag, tag + "<w:dataBinding/>"),
            empty.replace(tag, tag + "<w:showingPlcHdr/>"),
            empty.replace(tag, tag + "<w:placeholder/>"),
            empty.replace(tag, tag + "<w:lock/>"),
            empty.replace(tag, tag.repeat(2)),
            empty.replace(tag, """<w:tag unexpected="editor label"/>"""),
            empty.replace("<w:sdtEndPr/>", "<w:sdtEndPr><w:rPr/></w:sdtEndPr>"),
        )) {
            val changed = document(invalid)
            assertFalse(WordInlineContentControls.normalizeSource(changed, context))
            assertTrue(changed.descendants().any { it.name.localPart == "sdt" })
        }
    }

    @Test
    fun `an untyped control keeps run formatting proofing markers and the original hyperlink`() {
        val content = """<w:proofErr w:type="spellStart"/><w:r><w:rPr><w:b/></w:rPr><w:lastRenderedPageBreak/><w:t>Format</w:t></w:r>
            <w:proofErr w:type="spellEnd"/><w:hyperlink w:anchor="destination"><w:r><w:t>Link</w:t></w:r></w:hyperlink>"""
        fun source(items: String) = xml.read("""
            <w:document xmlns:w="$word"><w:body><w:p><w:sdt><w:sdtPr><w:id w:val="42"/></w:sdtPr>
              <w:sdtEndPr/><w:sdtContent>$items</w:sdtContent></w:sdt></w:p></w:body></w:document>
        """.trimIndent().toByteArray())
        val original = source(content)
        val items = original.descendants().single { it.name.localPart == "sdtContent" }.elements()
        assertTrue(WordInlineContentControls.normalizeSource(original, context))
        assertEquals(items, original.descendants().single { it.name.localPart == "p" }.elements())
        for (invalid in listOf(
            content.replace("spellStart", "unknown"),
            content.replace("<w:t>Link</w:t>", "<w:fldChar/>"),
            content.replace("<w:lastRenderedPageBreak/>", """<w:br w:type="page"/>"""),
            content.replace("<w:lastRenderedPageBreak/>", """<w:lastRenderedPageBreak w:val="1"/>"""),
        )) {
            assertFalse(WordInlineContentControls.normalizeSource(source(invalid), context))
        }
    }

    @Test
    fun `stored text inside a link ignores validated Word caret formatting`() {
        val style = """<w:rPr><w:b/><w:bCs/><w:color w:val="7030A0"/><w:sz w:val="24"/></w:rPr>"""
        val saved = """<w:r><w:rPr><w:i/></w:rPr><w:t>Link text</w:t></w:r>"""
        fun source(metadata: String, text: String = saved) = xml.read("""
            <w:document xmlns:w="$word"><w:body><w:p><w:hyperlink w:anchor="destination">
               <w:sdt><w:sdtPr>$metadata<w:id w:val="42"/></w:sdtPr><w:sdtEndPr/>
                 <w:sdtContent>$text</w:sdtContent></w:sdt>
            </w:hyperlink></w:p></w:body></w:document>
        """.trimIndent().toByteArray())
        val nested = source(style)
        val link = nested.descendants().single { it.name.localPart == "hyperlink" }
        val run = nested.descendants().single { it.name.localPart == "r" }
        assertTrue(WordInlineContentControls.normalizeSource(nested, context))
        assertSame(run, link.elements().single())
        assertFalse(WordInlineContentControls.normalizeSource(source(style + "<w:dataBinding/>"), context))
        assertFalse(WordInlineContentControls.normalizeSource(source(style.replace("7030A0", "invalid")), context))
        assertFalse(WordInlineContentControls.normalizeSource(source(style, "<w:hyperlink>$saved</w:hyperlink>"), context))
    }

    @Test
    fun `saved body insertion style accepts known values and rejects foreign or invalid properties`() {
        fun style(contents: String) = xml.read("""<w:rPr xmlns:w="$word" xmlns:other="urn:test">$contents</w:rPr>""".toByteArray())
        val known = """<w:rFonts w:ascii="A" w:cstheme="minorBidi"/><w:lang w:val="es-ES_tradnl"/>
            <w:color w:val="auto" w:themeColor="accent1"/><w:sz w:val="24"/><w:szCs w:val="1638"/>"""
        assertTrue(WordInlineContentControls.insertionStyle(style(known), savedBodyMetadata = true))
        assertFalse(WordInlineContentControls.insertionStyle(style(known)))
        for (content in listOf(
            "<w:rFonts/>",
            """<w:rFonts w:ascii=" "/>""",
            """<w:rFonts w:ascii="${"a".repeat(1025)}"/>""",
            """<w:rFonts w:cstheme="unknown"/>""",
            """<w:rFonts other:ascii="A"/>""",
            """<w:color w:val="unknown"/>""",
            """<w:color w:val="FFFFFF" w:themeColor="unknown"/>""",
            """<w:lang w:val="unknown_locale"/>""",
            """<w:lang w:val="en-GB" w:other="unknown"/>""",
            """<w:sz w:val="1639"/>""",
            """<w:sz w:val="0"/>""",
            """<w:sz w:val="14">text</w:sz>""",
            """<w:sz w:val="14"><w:unknown/></w:sz>""",
            """<w:sz/><w:sz/>""",
        )) {
            assertFalse(WordInlineContentControls.insertionStyle(style(content), savedBodyMetadata = true), content)
        }
    }
}
