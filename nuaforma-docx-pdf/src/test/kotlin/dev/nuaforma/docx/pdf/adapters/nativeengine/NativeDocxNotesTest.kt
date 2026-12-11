package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeDocxNotesTest {
    private val namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)

    private fun xml(text: String) = ConversionXml(GenerationContext()).read(text.toByteArray())

    private fun properties(text: String, kind: PdfNoteKind = PdfNoteKind.FOOTNOTE) =
        NativeDocxNotes.properties(xml("<w:pr xmlns:w=\"$namespace\">$text</w:pr>"), kind, NativeDocxNotes.defaults().getValue(kind), ::fail)

    private fun notes(content: String, policy: NativeDocxNotes.Numbering = NativeDocxNotes.defaults().getValue(PdfNoteKind.FOOTNOTE)) =
        NativeDocxNotes(mapOf(PdfNoteKind.FOOTNOTE to xml("<w:footnotes xmlns:w=\"$namespace\">$content</w:footnotes>")), mapOf(PdfNoteKind.FOOTNOTE to policy), ::fail)

    private val style = PdfTextStyle("regular", 9f)

    @Test fun `source order determines decimal roman and alphabetic note labels independently of source IDs`() {
        for ((format, expected) in listOf("decimal" to listOf("3", "4"), "lowerRoman" to listOf("iii", "iv"),
            "upperRoman" to listOf("III", "IV"), "lowerLetter" to listOf("c", "d"), "upperLetter" to listOf("C", "D"))) {
            val policy = properties("<w:numFmt w:val=\"$format\"/><w:numStart w:val=\"3\"/><w:numRestart w:val=\"continuous\"/>")
            val source = notes("<w:footnote w:id=\"8\"><w:p/></w:footnote><w:footnote w:id=\"0\"><w:p/></w:footnote>", policy)
            assertEquals("source-footnote0", source.call(PdfNoteKind.FOOTNOTE, "0", style, null).noteId)
            source.call(PdfNoteKind.FOOTNOTE, "8", style, null)
            val values = source.readDefinitions { _, _, _ -> listOf(PdfParagraph(listOf(PdfNoteLabel(style), PdfTextRun(" Note", style)))) }
            assertEquals(expected, values.map { it.number.text })
        }
        assertEquals(PdfNumberFormat.LOWER_ROMAN, NativeDocxNotes.defaults().getValue(PdfNoteKind.ENDNOTE).format)
        assertEquals(1, properties("<w:pos w:val=\"docEnd\"/>", PdfNoteKind.ENDNOTE).start)
        assertEquals(1, properties("<w:footnote w:id=\"-1\"/><w:footnote w:id=\"0\"/>").start)
    }

    @Test
    fun `Chicago symbols follow Word four symbol cycles and preserve independent note counters`() {
        for (kind in PdfNoteKind.entries) {
            val name = NativeDocxNotes.kindName(kind)
            val policy = properties("<w:numFmt w:val=\"chicago\"/>", kind)
            val content = (1..12).joinToString("") { "<w:$name w:id=\"$it\"><w:p/></w:$name>" }
            val root = xml("<w:${name}s xmlns:w=\"$namespace\">$content</w:${name}s>")
            val source = NativeDocxNotes(mapOf(kind to root), mapOf(kind to policy), ::fail)
            for (id in 1..12) source.call(kind, id.toString(), style, null)
            assertEquals(listOf("*", "\u2020", "\u2021", "\u00a7", "**", "\u2020\u2020", "\u2021\u2021", "\u00a7\u00a7", "***", "\u2020\u2020\u2020", "\u2021\u2021\u2021", "\u00a7\u00a7\u00a7"),
                source.readDefinitions { _, _, _ -> listOf(PdfParagraph(listOf(PdfNoteLabel(style)))) }.map { it.number.text })
            val override = NativeDocxNotes.properties(xml("<w:pr xmlns:w=\"$namespace\"><w:numFmt w:val=\"decimal\"/></w:pr>"), kind, policy, ::fail)
            assertFalse(override.chicago)
        }
        for (start in listOf(128, 129)) {
            val source = notes("<w:footnote w:id=\"1\"><w:p/></w:footnote>", properties("<w:numFmt w:val=\"chicago\"/><w:numStart w:val=\"$start\"/>"))
            if (start == 129) assertThrows(IllegalArgumentException::class.java) { source.call(PdfNoteKind.FOOTNOTE, "1", style, null) }
            else {
                source.call(PdfNoteKind.FOOTNOTE, "1", style, null)
                assertEquals("\u00a7".repeat(32), source.readDefinitions { _, _, _ -> listOf(PdfParagraph(listOf(PdfNoteLabel(style)))) }.single().number.text)
            }
        }
    }

    @Test
    fun `automatic single line separators retain the qualified geometry and reject structural or effective changes`() {
        val policy = properties("<w:footnote w:id=\"-1\"/>")
        val base = "<w:footnote w:type=\"separator\" w:id=\"-1\"><w:p><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:r><w:separator/></w:r></w:p></w:footnote>"
        assertNotNull(notes(base, policy))
        assertNotNull(notes(base.replace(" w:after=\"0\"", ""), policy))
        for (bad in listOf(base.replace("240", "360"), base.replace("w:after=\"0\"", "w:after=\"120\""),
            base.replace("w:lineRule=\"auto\"", "w:lineRule=\"atLeast\""), base.replace("<w:separator/>", "<w:r><w:separator/></w:r>"),
            base.replace("</w:pPr>", "<w:spacing/></w:pPr>"))) {
            assertThrows(IllegalArgumentException::class.java, { notes(bad, policy) }, bad)
        }
    }

    @Test
    fun `only policy-only note stories may retain multiple empty separator paragraphs`() {
        for (kind in PdfNoteKind.entries) {
            val name = NativeDocxNotes.kindName(kind)
            val policy = NativeDocxNotes.defaults().getValue(kind)
            fun separator(type: String, id: Int, trailing: String) =
                """<w:$name w:type="$type" w:id="$id"><w:p><w:r><w:$type/></w:r></w:p>$trailing</w:$name>"""
            fun read(text: String) = NativeDocxNotes(
                mapOf(kind to xml("""<w:${name}s xmlns:w="$namespace">$text</w:${name}s>""")),
                mapOf(kind to policy),
                ::fail,
            )
            val empty = "<w:p/>"
            val separator = separator("separator", -1, empty.repeat(2))
            val continuation = separator("continuationSeparator", 0, empty.repeat(4))
            val inactive = read(separator + continuation)
            assertTrue(inactive.readDefinitions { _, _, _ -> error("A policy-only story cannot render notes") }.isEmpty())
            assertThrows(IllegalArgumentException::class.java) {
                read(separator + continuation + """<w:$name w:id="1"><w:p/></w:$name>""")
            }
            for (invalid in listOf(empty.repeat(9), "<w:p><w:pPr/></w:p>", """<w:p unexpected="1"/>""")) {
                assertThrows(IllegalArgumentException::class.java) { read(separator("separator", -1, invalid)) }
            }
        }
    }

    @Test fun `invalid policies and changed separator geometry are rejected rather than silently normalized`() {
        for (property in listOf("<w:numFmt w:val=\"unknown\"/>", "<w:numStart w:val=\"0\"/>",
            "<w:numRestart w:val=\"eachPage\"/>", "<w:pos w:val=\"beneathText\"/>",
            "<w:numStart w:val=\"1\"/><w:numStart w:val=\"2\"/>", "<w:unknown w:val=\"1\"/>",
            "<w:numFmt/>", "<w:numFmt w:val=\"decimal\"><w:numStart/></w:numFmt>", "<w:footnote/>",
            "<w:footnote w:id=\"bad\"/>")) assertThrows(IllegalArgumentException::class.java, { properties(property) }, property)
        for (content in listOf("<w:footnote w:id=\"-2\"><w:p/></w:footnote>",
            "<w:footnote w:id=\"1\"/><w:footnote w:id=\"1\"/>", "<w:footnote w:id=\"bad\"/>",
            "<w:footnote w:type=\"unknown\" w:id=\"-1\"/>",
            "<w:footnote w:type=\"separator\" w:id=\"-1\"><w:p><w:r><w:t>Visible</w:t></w:r></w:p></w:footnote>",
            "<w:footnote w:type=\"separator\" w:id=\"-1\"><w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr><w:r><w:separator/></w:r></w:p></w:footnote>",
            "<w:footnote w:type=\"continuationNotice\" w:id=\"-1\"><w:p><w:r><w:t>Continued</w:t></w:r></w:p></w:footnote>"))
            assertThrows(IllegalArgumentException::class.java, { notes(content) }, content)
        val source = notes("<w:footnote w:id=\"1\"><w:p/></w:footnote>")
        assertThrows(IllegalArgumentException::class.java) { source.call(PdfNoteKind.FOOTNOTE, "2", style, null) }
        source.call(PdfNoteKind.FOOTNOTE, "1", style, null)
        assertThrows(IllegalArgumentException::class.java) { source.call(PdfNoteKind.FOOTNOTE, "1", style, null) }
        assertThrows(IllegalArgumentException::class.java) {
            notes("<w:footnote w:id=\"1\"><w:p/></w:footnote>", properties("<w:footnote w:id=\"1\"/>"))
        }
        assertThrows(IllegalArgumentException::class.java) { properties("<w:footnote w:id=\"-1\"/><w:footnote w:id=\"-1\"/>") }
        val separator = "<w:footnote w:type=\"separator\" w:id=\"-1\"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>"
        assertNotNull(notes(separator, properties("<w:footnote w:id=\"-1\"/>")))
    }

    @Test fun `separator failures focus the actual note instead of a later unrelated note part`() {
        val root = xml("""<w:footnotes xmlns:w="$namespace"><w:footnote w:type="separator" w:id="-1"><w:p unexpected="1"><w:r><w:separator/></w:r></w:p></w:footnote></w:footnotes>""")
        var focused: dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement? = null
        assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNotes(mapOf(PdfNoteKind.FOOTNOTE to root), NativeDocxNotes.defaults(), ::fail) { focused = it }
        }
        assertSame(root.elements().single(), focused)
    }

    @Test
    fun `blank endnote policies are available only when there are no numbered endnotes`() {
        val separator = """<w:endnote w:type="separator" w:id="-1"><w:p><w:pPr>
            <w:spacing w:line="20" w:lineRule="exact"/><w:rPr><w:sz w:val="24"/></w:rPr>
            </w:pPr></w:p></w:endnote>"""
        val continuation = """<w:endnote w:type="continuationSeparator" w:id="0"><w:p><w:r>
            <w:rPr><w:sz w:val="24"/></w:rPr><w:t xml:space="preserve"> </w:t></w:r></w:p></w:endnote>"""
        val notice = continuation.replace("continuationSeparator", "continuationNotice").replace("w:id=\"0\"", "w:id=\"1\"")
        val kind = PdfNoteKind.ENDNOTE
        val numbering = NativeDocxNotes.defaults() + (kind to properties("""<w:endnote w:id="-1"/><w:endnote w:id="0"/>""", kind))
        fun read(content: String) = NativeDocxNotes(
            mapOf(kind to xml("""<w:endnotes xmlns:w="$namespace">$content</w:endnotes>""")), numbering, ::fail)

        val metadata = read(separator + continuation + notice)
        assertTrue(metadata.readDefinitions { _, _, _ -> fail("This source contains no numbered endnotes") }.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { metadata.call(kind, "1", style, null) }
        for (invalid in listOf(
            continuation.replace("> </w:t>", ">Continued</w:t>"),
            continuation.replace("> </w:t>", "><w:tab/></w:t>"),
            continuation + """<w:endnote w:id="2"><w:p/></w:endnote>""",
        )) assertThrows(IllegalArgumentException::class.java) { read(separator + invalid + notice) }
    }

    @Test
    fun `empty continuation notices may declare zero clearance while active ones still fail`() {
        val policy = properties("""<w:footnote w:id="-19"/>""")
        val blank = """<w:footnote w:id="-19" w:type="continuationNotice"><w:p><w:pPr>
            <w:spacing w:before="0" w:after="0"/></w:pPr></w:p></w:footnote>"""
        assertNotNull(notes(blank + """<w:footnote w:id="2"><w:p/></w:footnote>""", policy))
        for (invalid in listOf(blank.replace("before=\"0\"", "before=\"60\""),
            blank.replace("after=\"0\"", "after=\"60\""),
            blank.replace("</w:p>", "<w:r><w:t>Notice</w:t></w:r></w:p>"))) {
            assertThrows(IllegalArgumentException::class.java) { notes(invalid, policy) }
        }
    }

    @Test
    fun `an ordinary blank automatic notice is measured only when its policy is referenced`() {
        val regular = """<w:footnote w:id="2"><w:p/></w:footnote>"""
        val blank = """<w:footnote w:id="-19" w:type="continuationNotice"><w:p><w:pPr>
            <w:spacing w:after="0" w:line="240" w:lineRule="auto"/></w:pPr></w:p></w:footnote>"""
        val marker = PdfParagraph(listOf(PdfNoteLabel(style), PdfTextRun(" one", style)))
        val notice = PdfParagraph(listOf(PdfTextRun(" ", style)))
        for (referenced in listOf(true, false)) {
            val policy = if (referenced) properties("""<w:footnote w:id="-19"/>""") else NativeDocxNotes.defaults().getValue(PdfNoteKind.FOOTNOTE)
            val source = notes(blank + regular, policy)
            source.call(PdfNoteKind.FOOTNOTE, "2", style, null)
            val result = source.readDefinitions { node, _, _ ->
                listOf(if (node.attribute(namespace, "type") == "continuationNotice") notice else marker)
            }.single()
            if (referenced) assertSame(notice, result.blankContinuationNotice) else assertNull(result.blankContinuationNotice)
        }
        assertThrows(IllegalArgumentException::class.java) { notes(blank.replace("after=\"0\"", "after=\"60\"") + regular) }

        val endnotePolicy = properties("""<w:endnote w:id="-19"/>""", PdfNoteKind.ENDNOTE)
        val endBlank = blank.replace("w:footnote", "w:endnote")
        fun endnotes(xml: String) = NativeDocxNotes(mapOf(PdfNoteKind.ENDNOTE to this.xml("<w:endnotes xmlns:w=\"$namespace\">$xml</w:endnotes>")),
            mapOf(PdfNoteKind.ENDNOTE to endnotePolicy), ::fail)
        assertNotNull(endnotes(endBlank))
        assertThrows(IllegalArgumentException::class.java) { endnotes(endBlank + regular.replace("w:footnote", "w:endnote")) }
    }
    @Test
    fun `style references on policy-only separators do not affect either note story`() {
        for (kind in PdfNoteKind.entries) {
            val name = NativeDocxNotes.kindName(kind)
            fun policy(id: Int, control: String, style: String = """<w:pStyle w:val="SeparatorStyle"/>""") =
                """<w:$name w:id="$id" w:type="$control"><w:p><w:pPr>$style</w:pPr><w:r><w:$control/></w:r></w:p></w:$name>"""

            fun read(content: String): NativeDocxNotes = NativeDocxNotes(
                mapOf(kind to xml("""<w:${name}s xmlns:w="$namespace">$content</w:${name}s>""")),
                NativeDocxNotes.defaults(), ::fail, isParagraphStyle = { it == "SeparatorStyle" },
            )

            val both = policy(-1, "separator") + policy(0, "continuationSeparator")
            assertTrue(read(both).readDefinitions { _, _, _ -> error("An unused separator must not be read as a note") }.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { read(both + """<w:$name w:id="1"><w:p/></w:$name>""") }
            assertThrows(IllegalArgumentException::class.java) { read(policy(-1, "separator", """<w:pStyle w:val="Missing"/>""")) }
            assertThrows(IllegalArgumentException::class.java) { read(policy(-1, "separator",
                """<w:pStyle w:val="SeparatorStyle"><w:t>visible</w:t></w:pStyle>""")) }
        }
    }

}
