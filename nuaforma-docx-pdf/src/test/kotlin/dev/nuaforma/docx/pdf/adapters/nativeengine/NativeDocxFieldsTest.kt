package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeDocxFieldsTest {

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)

    private fun parse(code: String) = NativeDocxFields.instruction(code, ::fail)

    private fun normalize(content: String): String {
        val xml = ConversionXml(GenerationContext())
        val root = xml.read(("<w:body xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">$content</w:body>").toByteArray())
        NativeDocxFields.normalize(root, ::fail)
        return xml.write(root).decodeToString()
    }
    private fun control(value: String) = "<w:r><w:fldChar w:fldCharType=\"$value\"/></w:r>"

    private fun instruction(code: String) = "<w:r><w:instrText>$code</w:instrText></w:r>"

    @Test
    fun `closing contents marker preserves its section paragraph only after the cache ends`() {
        val code = instruction("TOC \\o &quot;1-2&quot; \\h")
        val start = control("begin") + code + control("separate")
        val boundary = """<w:pPr><w:sectPr><w:type w:val="nextPage"/></w:sectPr></w:pPr>"""
        val cache = "<w:r><w:t>OUTDATED CONTENTS</w:t></w:r>"
        val end = control("end")
        val following = "<w:p><w:r><w:t>NEXT SECTION</w:t></w:r></w:p>"
        assertEquals(normalize("<w:p>$start$cache$end</w:p><w:p>$boundary</w:p>$following"),
            normalize("<w:p>$start$cache</w:p><w:p>$boundary$end</w:p>$following"))
        assertThrows(IllegalArgumentException::class.java) {
            normalize("<w:p>$start</w:p><w:p>$boundary$cache</w:p><w:p>$end</w:p>$following")
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalize("<w:p>$start</w:p><w:p>$boundary$cache$end</w:p>$following")
        }
    }

    @Test
    fun `contents select explicit Word styles using either list separator`() {
        val names = mapOf("custom title" to 1, "details" to 0)
        assertEquals(names, parse("""TOC \t "Custom Title,2,Details,1" \h""").contentsStyles)
        val mixed = parse("""TOC \o "1-3" \t "CUSTOM TITLE;2;Details;1" \h""")
        assertEquals(names, mixed.contentsStyles)
        assertTrue(mixed.contentsOutline)
        for (argument in listOf("A,2,B;1", "A,2,B", "A,0", "A,10", "A,1,a,2", "A,1,", ",2"))
            assertThrows(IllegalArgumentException::class.java) { parse("""TOC \t "$argument"""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""TOC \t A,2""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""TOC \t "A,2" \u""") }
    }

    @Test fun `field grammar keeps only explicit decimal and linked reference policies`() {
        val sequence = parse("seq Figures \\r 4 \\* ARABIC \\* MERGEFORMAT")
        assertEquals(4, sequence.restart)
        assertEquals("Figures", sequence.argument)
        assertTrue(parse("SEQ Figures \\c").repeat)
        assertEquals(1, parse("SEQ Figures \\s 2").headingReset)
        assertEquals("REF", parse("ref \"_Ref123\" \\h").kind)
        assertEquals(NativeDocxFields.ReferenceNumber.CURRENT_LEVEL, parse("REF _Ref123 \\n \\h").referenceNumber)
        assertThrows(IllegalArgumentException::class.java) { parse("REF _Ref123 \\n \\r") }
        assertTrue(parse("PAGEREF _Ref123 \\h").linked)
        val contents = parse("TOC \\o \"2-4\" \\h \\u \\z")
        assertEquals(1, contents.firstLevel); assertEquals(3, contents.lastLevel)
        assertFalse(parse("PAGE \\* ARABIC").linked)
    }

    @Test
    fun `ordinary decimal picture leaves the qualified live page fields unchanged`() {
        for (kind in listOf("PAGE", "NUMPAGES", "SECTIONPAGES")) {
            assertEquals(parse("$kind \\* MERGEFORMAT"), parse("""$kind \# "0" \* MERGEFORMAT"""))
            assertEquals(parse(kind), parse("$kind \\# 0"))
        }
        for (invalid in listOf("""PAGE \# "00"""", """PAGE \# "#,##0"""", "PAGE \\#",
            "PAGE \\# 0 \\# 0", "PAGEREF _Here \\# 0", "SEQ Example \\# 0")) {
            assertThrows(IllegalArgumentException::class.java) { parse(invalid) }
        }
    }

    @Test
    fun `nonprinting literal SET fields do not require a result separator or cached sample`() {
        val content = "<w:p>${control("begin")}${instruction("SET Choice &quot;M&quot;")}${control("end")}</w:p>"
        val result = normalize(content)
        assertTrue(result.contains("fldSimple") && result.contains("SET Choice"))
        assertFalse(result.contains("fldChar"))
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("SET Choice &quot;M&quot;", "DOCPROPERTY Title")) }
    }

    @Test
    fun `complex checkbox metadata remains associated with its field and cannot hide in other controls`() {
        val xml = ConversionXml(GenerationContext())
        val form = "<w:ffData><w:checkBox><w:sizeAuto/><w:default w:val=\"0\"/></w:checkBox></w:ffData>"
        val begin = "<w:r><w:rPr><w:b/></w:rPr><w:fldChar w:fldCharType=\"begin\">$form</w:fldChar></w:r>"
        val content = "<w:p>$begin${instruction("FORMCHECKBOX")}${control("separate")}<w:r><w:t>stale</w:t></w:r>${control("end")}</w:p>"
        val root = xml.read("""<w:body xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">$content</w:body>""".toByteArray())
        val forms = java.util.IdentityHashMap<dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement, NativeDocxFields.Form>()
        NativeDocxFields.normalize(root, ::fail, forms)
        val field = root.elements().single().elements().single()
        assertSame(forms.keys.single(), field)
        assertEquals("ffData", forms.getValue(field).data.name.localPart)
        assertEquals("b", forms.getValue(field).properties!!.elements().single().name.localPart)
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("FORMCHECKBOX", "PAGE")) }
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace(form, "")) }
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("w:fldCharType=\"begin\"", "w:fldCharType=\"separate\"")) }
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("<w:rPr><w:b/></w:rPr>", "<w:rPr><w:b/></w:rPr><w:rPr/>")) }
    }

    @Test
    fun `embedded form bookmark retains the current text range`() {
        val start = """<w:bookmarkStart w:id="9" w:name="FormName"/>"""
        val end = """<w:bookmarkEnd w:id="9"/>"""
        val opening = """<w:r><w:fldChar w:fldCharType="begin"><w:ffData><w:name w:val="FormName"/><w:textInput/></w:ffData></w:fldChar></w:r>"""
        val content = instruction("FORMTEXT") + control("separate") + "<w:r><w:t>Current text</w:t></w:r>" + control("end")

        fun qualify(body: String): String {
            val context = GenerationContext()
            val xml = ConversionXml(context)
            val root = xml.read("""<w:body xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:p>$body</w:p></w:body>""".toByteArray())
            NativeDocxFields.normalizeFormBookmarks(root, context, {}, {}, ::fail)
            NativeDocxFields.normalize(root, ::fail)
            return xml.write(root).decodeToString()
        }

        assertEquals(qualify(start + opening + content + end), qualify(opening + start + content + end))
        assertThrows(IllegalArgumentException::class.java) { qualify(opening + start + content + end.replace("9", "8")) }
        assertThrows(IllegalArgumentException::class.java) { qualify(opening + start + content + end + end) }
        assertThrows(IllegalArgumentException::class.java) { qualify(opening + start.replace("FormName", "Other") + content + end) }
    }

    @Test fun `malformed unknown excessive and contradictory field instructions reject`() {
        for (code in listOf("", "a".repeat(2_049), "REF \"unclosed", "REF \"_Ref\"tail", "REF bad/name", "REF", "DDEAUTO server", "SEQ X \\s 10",
            "SEQ X \\r -1", "SEQ X \\r 2 \\r 3", "SEQ X \\c \\n", "SEQ X \\r 2 \\s 1", "SEQ X \\* ROMAN", "SEQ X \\* ARABIC \\* ARABIC",
            "TOC", "TOC \\o \"4-2\"", "TOC \\o \"1-10\"", "TOC \\o \"1-x\"", "PAGE \\h", "REF _Ref \\p", "PAGE\u0000"))
            assertThrows(IllegalArgumentException::class.java, { parse(code) }, code)
    }

    @Test fun `complex fields preserve complete cached result bookmarks and ignore the cached value`() {
        val start = "<w:bookmarkStart w:id=\"1\" w:name=\"_Ref\"/>"
        val end = "<w:bookmarkEnd w:id=\"1\"/>"
        val field = control("begin") + instruction("SEQ Figures") + control("separate") + start + "<w:r><w:t>999</w:t></w:r>" + end + control("end")
        val result = normalize("<w:p>$field</w:p>")
        assertTrue(result.indexOf("bookmarkStart") < result.indexOf("fldSimple"))
        assertTrue(result.lastIndexOf("bookmarkEnd") > result.lastIndexOf("fldSimple"))
        assertFalse(result.contains("fldChar"))
        for (invalid in listOf(control("end"), control("separate"), control("begin"), control("begin") + instruction("PAGE") + control("end"),
            control("begin") + instruction("PAGE") + control("separate") + control("separate"), control("unknown"),
            control("begin") + instruction("PAGE") + control("begin"),
            field.replace(control("begin"), "<w:r><w:fldChar w:fldCharType=\"begin\" w:fldLock=\"1\"/></w:r>"),
            field.replace(start, "<w:r><w:t>partial</w:t></w:r>$start"), field.replace(start, "<w:sdt/>$start")))
            assertThrows(IllegalArgumentException::class.java) { normalize("<w:p>$invalid</w:p>") }
    }

    @Test
    fun aPlainTitleRemainsSeparateWhenCachedContentsStartInTheNextParagraph() {
        val title = "<w:r><w:rPr><w:b/></w:rPr><w:t>Contents title</w:t></w:r>"
        val begin = control("begin") + instruction("TOC \\o &quot;1-2&quot; \\h") + control("separate")
        val cached = "<w:r><w:t>Cached entry</w:t></w:r>"
        val isolatedOpening = normalize("<w:p>$title$begin</w:p><w:p>$cached${control("end")}</w:p>")
        assertEquals(2, Regex("<w:p>").findAll(isolatedOpening).count())
        val paragraphs = ConversionXml(GenerationContext()).read(isolatedOpening.toByteArray()).elements()
        assertEquals(listOf("r"), paragraphs[0].elements().map { it.name.localPart })
        assertEquals(listOf("fldSimple"), paragraphs[1].elements().map { it.name.localPart })
        assertTrue(isolatedOpening.contains("Contents title"))
        assertFalse(isolatedOpening.contains("fldChar"))
        val mixed = "<w:p>$title$begin$cached</w:p><w:p>$cached${control("end")}</w:p>"
        assertEquals("Contents must occupy standalone paragraphs",
            assertThrows(IllegalArgumentException::class.java) { normalize(mixed) }.message)
    }

    @Test fun `only identified standalone contents may replace a multi paragraph field cache`() {
        val begin = control("begin") + instruction("TOC \\o &quot;1-2&quot; \\h") + control("separate")
        val cache = "<w:r><w:t>outdated</w:t></w:r>"
        val content = "<w:p>$begin$cache</w:p><w:p>$cache${control("end")}</w:p>"
        val result = normalize(content)
        assertEquals(1, Regex("<w:p>").findAll(result).count())
        assertTrue(result.contains("fldSimple"))
        val followed = normalize(content + "<w:p><w:r><w:t>Following body content</w:t></w:r></w:p>")
        assertEquals(2, Regex("<w:p>").findAll(followed).count())
        assertTrue(followed.contains("Following body content"))
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("TOC \\o &quot;1-2&quot; \\h", "REF _Ref")) }
        assertThrows(IllegalArgumentException::class.java) { normalize(content.replace("<w:p>$begin", "<w:p>$cache$begin")) }
        val control = "<w:sdt><w:sdtPr><w:id w:val=\"1\"/><w:docPartObj><w:docPartGallery w:val=\"Table of Contents\"/><w:docPartUnique/></w:docPartObj></w:sdtPr><w:sdtContent>$content</w:sdtContent></w:sdt>"
        assertFalse(normalize(control).contains("sdt"))
        assertTrue(normalize(control.replace("Table of Contents", "Other gallery")).contains("sdt"))
    }
    @Test
    fun `stored contents entries require live internal bookmarks and leave page fields active`() {
        val start = control("begin") + instruction("""TOC \o &quot;1-3&quot; \h \z \u""") + control("separate")
        val end = control("end")
        val page = control("begin") + instruction("PAGEREF _Toc101 \\h") + control("separate") +
            "<w:r><w:t>9</w:t></w:r>" + end
        val title = "<w:p><w:r><w:t>Saved directory</w:t></w:r></w:p>"
        val entries = """<w:p>$start<w:hyperlink w:anchor="_Toc101"><w:r><w:t>Stored entry</w:t></w:r>
            <w:r><w:tab/></w:r>$page</w:hyperlink></w:p><w:p>$end</w:p>"""
        val gallery = """<w:sdt><w:sdtPr><w:docPartObj><w:docPartGallery w:val="Table of Contents"/>
            <w:docPartUnique/></w:docPartObj></w:sdtPr><w:sdtContent>$title$entries</w:sdtContent></w:sdt>"""
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val saved = WordSavedContents(context)
        val namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        fun result(names: Set<String>): String {
            val root = xml.read("""<w:body xmlns:w="$namespace">$gallery</w:body>""".toByteArray())
            NativeDocxFields.normalize(root, ::fail, useStoredContents = { saved.useEntries(it, names) })
            return xml.write(root).decodeToString()
        }
        val preserved = result(setOf("_Toc101"))
        assertTrue(preserved.contains("Stored entry"))
        assertTrue(preserved.contains("PAGEREF _Toc101"))
        assertFalse(preserved.contains("TOC \\o"))
        assertTrue(result(emptySet()).contains("TOC \\o"))
    }

    @Test
    fun `a saved watermark keeps its original drawing nodes including an empty end marker`() {
        val paragraph = "<w:p><w:r><w:pict/></w:r></w:p>"
        val properties = """<w:sdtPr><w:id w:val="-12"/><w:docPartObj><w:docPartGallery w:val="Watermarks"/>
            <w:docPartUnique/></w:docPartObj></w:sdtPr>"""
        val content = "<w:sdt>$properties<w:sdtEndPr/><w:sdtContent>$paragraph</w:sdtContent></w:sdt>"
        val namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val xml = ConversionXml(GenerationContext())
        fun read(value: String) = xml.read("<w:hdr xmlns:w=\"$namespace\">$value</w:hdr>".toByteArray())
        val root = read(content)
        val saved = root.elements().single().descendants().single { it.name.localPart == "p" }
        NativeDocxFields.normalize(root, ::fail)
        assertSame(saved, root.elements().single())
        for (invalid in listOf(content.replace("</w:sdtPr>", "<w:dataBinding/></w:sdtPr>"),
            content.replace("<w:sdtEndPr/>", "<w:sdtEndPr><w:rPr><w:b/></w:rPr></w:sdtEndPr>"),
            content.replace("<w:pict/>", "<w:t>Plain text</w:t>"))) {
            assertThrows(IllegalArgumentException::class.java) { NativeDocxFields.normalize(read(invalid), ::fail) }
        }
    }

    @Test
    fun `saved contents ignore only recognized control insertion and end mark formatting`() {
        val begin = control("begin") + instruction("TOC \\o &quot;1-2&quot; \\h") + control("separate")
        val cached = "<w:r><w:t>Cached entry</w:t></w:r>"
        val body = "<w:p>$begin$cached</w:p><w:p>$cached${control("end")}</w:p>"
        val gallery = """<w:id w:val="1"/><w:docPartObj><w:docPartGallery w:val="Table of Contents"/>
            <w:docPartUnique/></w:docPartObj>"""
        val formatting = """<w:rPr><w:rFonts w:ascii="Courier New"/><w:b w:val="0"/><w:color w:val="FF00FF"/>
            <w:sz w:val="144"/></w:rPr>"""
        fun wrapper(start: String, end: String) =
            "<w:sdt><w:sdtPr>$start$gallery</w:sdtPr>$end<w:sdtContent>$body</w:sdtContent></w:sdt>"
        assertEquals(normalize(wrapper("", "")), normalize(wrapper(formatting, "<w:sdtEndPr>$formatting</w:sdtEndPr>")))
        val active = formatting.replace("</w:rPr>", "<w:vanish/></w:rPr>")
        assertThrows(IllegalArgumentException::class.java) { normalize(wrapper(active, "")) }
        assertThrows(IllegalArgumentException::class.java) { normalize(wrapper("", "<w:sdtEndPr>$active</w:sdtEndPr>")) }
    }

    @Test
    fun `saved contents control distinguishes editing proxies from unknown font properties`() {
        val begin = control("begin") + instruction("TOC \\o &quot;1-2&quot; \\h") + control("separate")
        val cache = "<w:r><w:t>Old page reference</w:t></w:r>"
        val body = "<w:p>$begin$cache${control("end")}</w:p>"
        val gallery = """<w:docPartObj><w:docPartGallery w:val="Table of Contents"/><w:docPartUnique/></w:docPartObj>"""
        fun wrapper(open: String = "", end: String = "", contents: String = "<w:sdtContent>$body</w:sdtContent>") =
            "<w:sdt><w:sdtPr>$open$gallery</w:sdtPr>$end$contents</w:sdt>"
        val activeStyle = """<w:rPr><w:rFonts w:eastAsia="Liberation Sans" w:cstheme="majorBidi"/><w:bCs w:val="on"/>
            <w:szCs w:val="2"/><w:color w:val="auto" w:themeTint="AF" w:themeShade="0b"/>
            <w:lang w:val="fr-FR" w:eastAsia="ja-JP" w:bidi="x-none"/><w:noProof/></w:rPr>"""
        assertEquals(normalize(wrapper()), normalize(wrapper(activeStyle, "<w:sdtEndPr>$activeStyle</w:sdtEndPr>")))
        val rejected = listOf(
            "<w:rPr w:val=\"none\"/>", "<w:rPr>visible</w:rPr>",
            "<w:rPr><w:b/><w:b/></w:rPr>", "<w:rPr><x:b xmlns:x=\"urn:foreign\"/></w:rPr>",
            "<w:rPr><w:b>visible</w:b></w:rPr>", "<w:rPr><w:b><w:sz/></w:b></w:rPr>",
            "<w:rPr><w:b val=\"true\"/></w:rPr>", "<w:rPr><w:b w:extra=\"true\"/></w:rPr>",
            "<w:rPr><w:b w:val=\"bad\"/></w:rPr>", "<w:rPr><w:rFonts w:name=\"Real\"/></w:rPr>",
            "<w:rPr><w:rFonts w:ascii=\" \"/></w:rPr>", "<w:rPr><w:rFonts w:ascii=\"${"x".repeat(254)}\"/></w:rPr>",
            "<w:rPr><w:rFonts w:ascii=\"Normal&#x9;Font\"/></w:rPr>", "<w:rPr><w:szCs/></w:rPr>",
            "<w:rPr><w:szCs w:val=\"bad\"/></w:rPr>", "<w:rPr><w:szCs w:val=\"32768\"/></w:rPr>",
            "<w:rPr><w:color w:val=\"FFFF\"/></w:rPr>", "<w:rPr><w:color w:val=\"auto\" w:themeTint=\"nonhex\"/></w:rPr>",
            "<w:rPr><w:color w:val=\"auto\" w:other=\"none\"/></w:rPr>",
            """<w:rPr><w:lang w:val="fr..FR"/></w:rPr>""", """<w:rPr><w:lang w:other="fr-FR"/></w:rPr>""",
            """<w:rPr><w:noProof w:val="yes"/></w:rPr>""",
        )
        for (formatting in rejected) assertEquals("Unsupported contents control", assertThrows(IllegalArgumentException::class.java) {
            normalize(wrapper(formatting))
        }.message)
        for (end in listOf("<w:sdtEndPr w:val=\"1\"/>", "<w:sdtEndPr>text</w:sdtEndPr>",
            "<w:sdtEndPr><w:rPr/><w:rPr/></w:sdtEndPr>", "<w:sdtEndPr/><w:sdtEndPr/>")) {
            assertEquals("Unsupported contents control", assertThrows(IllegalArgumentException::class.java) {
                normalize(wrapper(end = end))
            }.message)
        }
        assertEquals("Missing contents control body", assertThrows(IllegalArgumentException::class.java) {
            normalize(wrapper(contents = ""))
        }.message)
        assertEquals("Contents control has no contents field", assertThrows(IllegalArgumentException::class.java) {
            normalize(wrapper(contents = "<w:sdtContent><w:p>$cache</w:p></w:sdtContent>"))
        }.message)
    }

}
