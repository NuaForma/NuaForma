package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordWhitespacePaddingTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"

    private fun reject(node: XmlElement, message: String): Nothing = throw NativeDocxReadException(message, "word/document.xml")

    @Test
    fun `ordinary text obeys the XML whitespace policy and malformed policies reject`() {
        for ((attribute, expected) in listOf("" to "content", "xml:space=\"default\"" to "content", "xml:space=\"preserve\"" to " content ")) {
            val node = xml.read("""<w:t xmlns:w="$word" $attribute> content </w:t>""".toByteArray())
            WordTextWhitespace.validateSource(node, context, ::reject)
            assertEquals(expected, WordTextWhitespace.visible(node, " content "))
        }
        for (attribute in listOf("xml:space=\"invalid\"", "w:space=\"preserve\"", "space=\"preserve\"")) {
            val node = xml.read("""<w:t xmlns:w="$word" $attribute> content </w:t>""".toByteArray())
            assertThrows(NativeDocxReadException::class.java) { WordTextWhitespace.validateSource(node, context, ::reject) }
        }
    }

    @Test
    fun `tracked saved spans retain word separators in the native paragraph`() {
        fun run(text: String, units: Int, policy: String = "") = """
            <w:r><w:rPr><w:spacing w:val="$units"/></w:rPr><w:t$policy>$text</w:t></w:r>"""
        fun read(policy: String = "", tracked: Boolean = true, separateSpaces: Boolean = false): String {
            val parts = PdfFixture.parts()
            val document = "word/document.xml"
            val original = parts.getValue(document).decodeToString()
            val spacing = if (tracked) -6 else 0
            val spans = if (separateSpaces) {
                run(" Alpha", spacing) + run(" ", spacing) + run("beta", spacing, policy) + run(" ", spacing)
            } else run(" Alpha ", spacing) + run("beta ", spacing, policy)
            val body = "<w:p>" + spans + run("gamma", spacing) + run(" ", spacing) + run("delta ", spacing) + "</w:p>"
            parts[document] = (original.substringBefore("<w:body>") + "<w:body>" + body +
                "<w:sectPr>" + original.substringAfter("<w:sectPr>")).toByteArray()
            val model = NativeDocxReader(context) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            return (model.blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text }
        }

        assertEquals("Alpha beta gamma delta", read())
        assertEquals("Alpha beta gamma delta", read(separateSpaces = true))
        assertEquals("Alpha betagamma delta", read(" xml:space=\"default\""))
        assertEquals("Alpha beta gamma delta", read(" xml:space=\"preserve\""))
        assertEquals("Alphabetagammadelta", read(tracked = false))
    }

    @Test
    fun `left-to-right marks inside or between ordinary text runs retain visible text and destinations`() {
        val parts = PdfFixture.parts()
        val document = "word/document.xml"
        val original = parts.getValue(document).decodeToString()
        val body = """<w:p><w:r><w:t>Start&#x200E;</w:t></w:r><w:bookmarkStart w:id="1" w:name="detail"/>
            <w:r><w:t>&#x200E;</w:t></w:r><w:r><w:t xml:space="preserve"> detail</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>"""
        parts[document] = (original.substringBefore("<w:body>") + "<w:body>" + body +
            "<w:sectPr>" + original.substringAfter("<w:sectPr>")).toByteArray()
        val model = NativeDocxReader(context) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val runs = (model.blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("Start", " detail"), runs.map { it.text })
        assertEquals("detail", runs.last().navigation?.destinations?.single()?.name)

        parts[document] = parts.getValue(document).decodeToString().replace("<w:r><w:t>&#x200E;</w:t></w:r>",
            """<w:r><w:rPr><w:sz w:val="64"/></w:rPr><w:t>&#x200E;</w:t></w:r>""").toByteArray()
        val styled = NativeDocxReader(context) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val styledRuns = (styled.blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>()
        assertTrue(styledRuns.any { it.text == "\u200E" })
    }

    @Test
    fun `other directional controls and right-to-left text prevent dropping direction marks`() {
        for (text in listOf("abc&#x200E;&#x200F;", "abc&#x200E;&#x202E;", "&#x05D0;&#x200E;", "&#x0661;&#x200E;")) {
            val paragraph = xml.read("""<w:p xmlns:w="$word"><w:r><w:t>$text</w:t></w:r></w:p>""".toByteArray())
            assertFalse(WordAuthoringMetadata.supportsInertLeftToRightMarks(paragraph, context))
        }
    }

    @Test
    fun `image extents retain original bounds namespaces structure and duplicate checks`() {
        val good = xml.read("""<wp:effectExtent xmlns:wp="$wp" l="12700" t="25400" r="38100" b="50800"/>""".toByteArray())
        assertEquals(PdfMargins(2f, 3f, 4f, 1f), WordInlineImagePadding.read(good, ::reject))
        for (attributes in listOf("l=\"0\" t=\"0\" r=\"0\"", "l=\"0\" t=\"0\" r=\"-1\" b=\"0\"", "l=\"0\" t=\"0\" r=\"182880001\" b=\"0\"", "l=\"0\" t=\"0\" r=\"0.5\" b=\"0\"", "l=\"0\" t=\"0\" r=\"0\" b=\"0\" extra=\"0\"")) {
            val node = xml.read("""<wp:effectExtent xmlns:wp="$wp" $attributes/>""".toByteArray())
            assertThrows(NativeDocxReadException::class.java) { WordInlineImagePadding.read(node, ::reject) }
        }
        val duplicate = xml.read("""<wp:inline xmlns:wp="$wp"><wp:effectExtent l="0" t="0" r="0" b="0"/><wp:effectExtent l="0" t="0" r="0" b="0"/></wp:inline>""".toByteArray())
        assertThrows(NativeDocxReadException::class.java) { WordInlineImagePadding.validateSource(duplicate, context, ::reject) }
        val foreign = xml.read("""<wp:inline xmlns:wp="$wp" xmlns:w="$word"><w:effectExtent l="0" t="0" r="0" b="0"/></wp:inline>""".toByteArray())
        assertThrows(NativeDocxReadException::class.java) { WordInlineImagePadding.validateSource(foreign, context, ::reject) }
    }

}
