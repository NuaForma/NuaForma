package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordTextAlignmentTest {
    private val word = PdfFixture.W

    private fun normalize(flags: String, text: String = "Latin Ελληνικά Кириллица 123", field: String? = null, story: String = "document") {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val parts = mapOf("word/story.xml" to xml.read("""<w:$story xmlns:w="$word"><w:p><w:pPr>$flags</w:pPr><w:r><w:t>$text</w:t></w:r><w:fldSimple w:instr="DOCPROPERTY sample"><w:r><w:t>cache</w:t></w:r></w:fldSimple></w:p></w:$story>""".toByteArray()))
        WordAutomaticTextSpacing(context).normalize(parts, { field }) { part, _, message -> NativeDocxReadException(message, part) }
    }

    private fun source(flags: String, body: String = "") {
        val parts = PdfFixture.parts()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace("<w:p><w:r>", "<w:p><w:pPr>$flags</w:pPr>$body<w:r>").toByteArray()
        NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
    }

    @Test
    fun `baseline and bounded automatic alignment pass the actual source reader`() {
        for (value in listOf("auto", "baseline")) assertDoesNotThrow { source("<w:textAlignment w:val=\"$value\"/>") }
        assertDoesNotThrow { normalize("<w:textAlignment w:val=\"auto\"/>") }
        assertDoesNotThrow { normalize("<w:textAlignment w:val=\"baseline\"/>", "中文 العربية") }
    }

    @Test
    fun `only qualified modern Word body justification enables compact interword spacing`() {
        fun policy(mode: Int, alignment: String, runProperties: String = "", family: String = "Verdana", spacing: String = ""): Float {
            val parts = PdfFixture.parts()
            fun edit(name: String, transform: (String) -> String) {
                parts[name] = transform(parts.getValue(name).decodeToString()).toByteArray()
            }
            edit("word/document.xml") { it.replace("<w:p><w:r><w:rPr><w:b/></w:rPr>",
                """<w:p><w:pPr>$spacing<w:jc w:val="$alignment"/></w:pPr><w:r>$runProperties""") }
            edit("word/styles.xml") { it.replace("DejaVu Sans", family) }
            edit("[Content_Types].xml") { it.replace("</Types>",
                """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""") }
            edit("word/_rels/document.xml.rels") { it.replace("</Relationships>",
                """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""") }
            parts["word/settings.xml"] = """<w:settings xmlns:w="$word"><w:compat><w:compatSetting w:name="compatibilityMode"
                w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/></w:compat></w:settings>""".toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
                .blocks.filterIsInstance<PdfParagraph>().single().justifiedSpaceCompression
        }
        assertEquals(.245f, policy(15, "both"))
        assertEquals(0f, policy(15, "left"))
        assertEquals(0f, policy(14, "both"))
        assertEquals(0f, policy(15, "both", family = "DejaVu Sans"))
        assertEquals(0f, policy(15, "both", """<w:rPr><w:u w:val="single"/></w:rPr>"""))
        val oneAndHalfLines = """<w:spacing w:line="360" w:lineRule="auto"/>"""
        val calibri12 = """<w:rPr><w:sz w:val="24"/></w:rPr>"""
        val calibri12Italic = """<w:rPr><w:i/><w:sz w:val="24"/></w:rPr>"""
        val calibri12Bold = """<w:rPr><w:b/><w:sz w:val="24"/></w:rPr>"""
        assertEquals(.235f, policy(15, "both", calibri12, "Calibri", oneAndHalfLines))
        assertEquals(.235f, policy(15, "both", calibri12Italic, "Calibri", oneAndHalfLines))
        assertEquals(.235f, policy(15, "both", calibri12Bold, "Calibri", oneAndHalfLines))
        assertEquals(0f, policy(15, "both", calibri12, "Calibri"))
        assertEquals(0f, policy(15, "both", calibri12.replace("24", "22"), "Calibri", oneAndHalfLines))

        val indented = """<w:ind w:left="720"/>"""
        val single = """<w:spacing w:line="240" w:lineRule="auto"/>"""
        val defaultLeading = single.replace("240", "276")
        for (line in listOf(single, single.replace("240", "259"), defaultLeading)) {
            assertEquals(.245f, policy(15, "both", calibri12, "Times New Roman", indented + line))
            assertEquals(0f, policy(15, "left", calibri12, "Times New Roman", indented + line))
            assertEquals(0f, policy(14, "both", calibri12, "Times New Roman", indented + line))
        }
        for (unqualified in listOf("239", "277")) {
            assertEquals(0f, policy(15, "both", calibri12, "Times New Roman", indented + single.replace("240", unqualified)))
        }
        assertEquals(0f, policy(15, "both", calibri12Bold, "Times New Roman", indented + defaultLeading))

        val expandedArial = """<w:rPr><w:sz w:val="20"/><w:w w:val="110"/><w:spacing w:val="-2"/></w:rPr>"""
        assertEquals(.235f, policy(15, "both", expandedArial, "Arial", oneAndHalfLines))
        assertEquals(0f, policy(15, "left", expandedArial, "Arial", oneAndHalfLines))
        assertEquals(0f, policy(15, "both", expandedArial.replace("110", "115"), "Arial", oneAndHalfLines))
    }

    @Test
    fun `unsupported positions malformed duplicate and misplaced properties remain errors`() {
        for (bad in listOf("<w:textAlignment/>", "<w:textAlignment w:val=\"justify\"/>", "<w:textAlignment val=\"auto\"/>", "<w:textAlignment w:val=\"auto\" extra=\"1\"/>",
            "<w:textAlignment w:val=\"auto\"/><w:textAlignment w:val=\"baseline\"/>",
            "<w:textAlignment w:val=\"auto\">text</w:textAlignment>", "<w:textAlignment w:val=\"auto\"><w:r/></w:textAlignment>",
            "<x:textAlignment xmlns:x=\"urn:other\" w:val=\"auto\"/>", "<w:rPr><w:textAlignment w:val=\"auto\"/></w:rPr>"))
            assertThrows(NativeDocxReadException::class.java, { source(bad) }, bad)
    }

    @Test
    fun `automatic alignment guards other scripts fullwidth and potential field text`() {
        for (text in listOf("中文", "العربية", "עברית", "हिन्दी", "Ａ", "\uD840\uDC00")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:textAlignment w:val=\"auto\"/>", text) }
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:textAlignment w:val=\"auto\"/>", field = text) }
        }
        for (story in listOf("hdr", "ftr", "footnotes", "endnotes"))
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:textAlignment w:val=\"auto\"/>", "עברית", story = story) }
        assertThrows(NativeDocxReadException::class.java) {
            source("<w:textAlignment w:val=\"auto\"/>", "<w:r><w:rPr><w:rtl/></w:rPr><w:t>Latin</w:t></w:r>")
        }
        val assignment = """<w:fldSimple w:instr='SET sample "中文"'><w:r><w:t>Latin cache</w:t></w:r></w:fldSimple>"""
        val error = assertThrows(NativeDocxReadException::class.java) { source("<w:textAlignment w:val=\"auto\"/>", assignment) }
        assertTrue(error.message.orEmpty().contains("Automatic paragraph text alignment"), error.message)
    }

}
