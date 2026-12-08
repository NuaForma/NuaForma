package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class InheritedRunLanguageTest {

    private fun language(direct: String, style: String = "", default: String = "en-GB"): String? {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replaceFirst("<w:rPr>", "<w:rPr><w:lang w:val=\"$default\"/>")
            .replace("</w:style>", "<w:rPr>$style</w:rPr></w:style>").toByteArray()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace("<w:rPr>", "<w:rPr>$direct").toByteArray()
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        return model.blocks.filterIsInstance<PdfParagraph>().first().runs.filterIsInstance<PdfTextRun>().first().style.languageTag
    }

    @Test
    fun `missing Latin language inherits defaults and style even after regional metadata is normalized`() {
        for (direct in listOf("<w:lang/>", "<w:lang w:eastAsia=\"fr-FR\"/>", "<w:lang w:bidi=\"ar-SA\" w:eastAsia=\"en-US\"/>")) {
            assertEquals("en-GB", language(direct))
            assertEquals("nl-NL", language(direct, "<w:lang w:val=\"nl-NL\"/>"))
        }
        assertEquals("en-GB", language("<w:lang/>", "<w:lang w:eastAsia=\"fr-FR\"/>"))
    }

    @Test
    fun `explicit Latin language continues to override and validate`() {
        assertEquals("ru-RU", language("<w:lang w:val=\"ru-RU\"/>", "<w:lang w:val=\"nl-NL\"/>"))
        for (bad in listOf("", "bad_tag", "a")) assertThrows(NativeDocxReadException::class.java) { language("<w:lang w:val=\"$bad\"/>") }
    }

    @Test
    fun `foreign nested and duplicate language declarations remain errors`() {
        for (bad in listOf("<w:lang val=\"en-GB\"/>", "<w:lang extra=\"1\"/>", "<w:lang><w:r/></w:lang>", "<w:lang>text</w:lang>",
            "<w:lang w:val=\"en-GB\"/><w:lang/>", "<x:lang xmlns:x=\"urn:other\"/>"))
            assertThrows(NativeDocxReadException::class.java, { language(bad) }, bad)
    }

    @Test
    fun `fully specified direct font defaults keep a complex-script paragraph independent of Word theme locales`() {
        val namespace = PdfFixture.W
        val part = "word/document.xml"
        val settings = "word/settings.xml"
        val rels = "word/_rels/document.xml.rels"
        val types = "[Content_Types].xml"
        val styles = "word/styles.xml"
        val parts = PdfFixture.parts()
        val original = parts.getValue(part).decodeToString()
        parts[part] = (original.substringBefore("<w:body>") + """
            <w:body><w:p><w:pPr><w:bidi/></w:pPr><w:r><w:t>العربية</w:t></w:r></w:p>
            <w:sectPr
        """.trimIndent() + original.substringAfter("<w:sectPr")).toByteArray()
        parts[styles] = parts.getValue(styles).decodeToString().replace("<w:rFonts ",
            """<w:rFonts w:cs="DejaVu Sans" w:eastAsia="DejaVu Sans" """).toByteArray()
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""").toByteArray()
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/$settings" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
        fun read(locale: String): List<String> {
            val saved = """<w:settings xmlns:w="$namespace"><w:themeFontLang w:val="$locale" w:bidi="ar-SA" w:eastAsia="ja-JP"/></w:settings>"""
            val families = mutableListOf<String>()
            val output = NativeDocxReader(GenerationContext()) { family, _, _ -> families.add(family); "regular" }
                .read(PdfFixture.zip(parts + (settings to saved.toByteArray())))
            val text = output.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs.filterIsInstance<PdfTextRun>() }
            assertEquals(listOf("العربية"), text.map { it.text })
            return families
        }
        assertTrue("DejaVu Sans" in read("en-GB"))
        val malformed = assertThrows(NativeDocxReadException::class.java) { read("bad locale") }
        assertEquals(settings, malformed.part)
        assertEquals("Invalid script theme font locale", malformed.message)
    }

}
