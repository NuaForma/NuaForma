package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordNumberingMetadataTest {
    private val context = GenerationContext()
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val word15 = "http://schemas.microsoft.com/office/word/2012/wordml"
    private val durable = "http://schemas.microsoft.com/office/word/2016/wordml/cid"

    private fun xml(content: String) = ConversionXml(context).read("""<w:numbering xmlns:w="$word" xmlns:w15="$word15" xmlns:w16cid="$durable">$content</w:numbering>""".toByteArray())

    private fun normalize(content: String) = xml(content).also { root -> WordNumberingMetadata(context).normalize(root) {
        NativeDocxReadException("Unsupported Word numbering metadata", "word/numbering.xml")
    } }

    @Test fun `gallery metadata and disabled section restarts retain printed list values`() {
        val source = """<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl></w:abstractNum><w:num w:numId="7"><w:abstractNumId w:val="0"/></w:num>"""
        val decorated = source.replace("w:abstractNumId=\"0\"", "w:abstractNumId=\"0\" w15:restartNumberingAfterBreak=\"0\"")
            .replace("w:ilvl=\"0\"", "w:ilvl=\"0\" w:tplc=\"04090001\" w:tentative=\"1\"")
            .replace("w:numId=\"7\"", "w:numId=\"7\" w16cid:durableId=\"123456789\"")
        val body = ConversionXml(context).read(("""<w:body xmlns:w="$word">""" +
            """<w:p><w:pPr><w:numPr><w:numId w:val="7"/></w:numPr></w:pPr></w:p>""".repeat(3) + "</w:body>").toByteArray())
        val expected = NativeDocxNumbering(xml(source), body) { emptyList() }
        val actual = NativeDocxNumbering(normalize(decorated + "<w:numIdMacAtCleanup w:val=\"2147483647\"/>"), body) { emptyList() }
        for (paragraph in body.elements()) assertEquals(expected.entry(paragraph)?.value, actual.entry(paragraph)?.value)
        assertNotNull(actual.entry(body.elements().first()))
        assertTrue(normalize("").elements().isEmpty())
    }

    @Test
    fun `section restarts reset the main list while manual breaks and frame lists retain continuity`() {
        val definition = """<w:abstractNum w:abstractNumId="0" w15:restartNumberingAfterBreak="1">
            <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl>
            </w:abstractNum><w:num w:numId="7"><w:abstractNumId w:val="0"/></w:num>"""
        val frameNamespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
        val numbering = """<w:numPr><w:numId w:val="7"/></w:numPr>"""
        val item = "<w:p><w:pPr>$numbering</w:pPr></w:p>"
        val frame = "<w:p><wps:wsp><w:txbxContent>$item$item</w:txbxContent></wps:wsp></w:p>"
        val boundary = "<w:p><w:pPr>$numbering<w:sectPr/></w:pPr></w:p>"
        val pageBreak = """<w:p><w:r><w:br w:type="page"/></w:r></w:p>"""
        val xml = """<w:body xmlns:w="$word" xmlns:wps="$frameNamespace">
            $item$pageBreak$item$frame$boundary$item$frame$item<w:sectPr/></w:body>"""
        val body = ConversionXml(context).read(xml.toByteArray())
        val actual = NativeDocxNumbering(normalize(definition), body) { emptyList() }
        val main = body.elements().mapNotNull { actual.entry(it)?.value?.ordinal }
        val frames = body.descendants().filter { it.name.localPart == "txbxContent" }
            .flatMap { it.elements() }.mapNotNull { actual.entry(it)?.value?.ordinal }.toList()
        assertEquals(listOf(1, 2, 3, 1, 2), main)
        assertEquals(listOf(1, 2, 3, 4), frames)
    }

    @Test
    fun `a declared inactive ideographic list does not reject another list in the document`() {
        val source = """<w:abstractNum w:abstractNumId="0">
            <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%1."/></w:lvl>
            </w:abstractNum><w:num w:numId="7"><w:abstractNumId w:val="0"/></w:num>"""
        val extra = source.replace("""w:abstractNumId="0"""", """w:abstractNumId="1"""")
            .replace("""w:numId="7"""", """w:numId="8"""").replace("""w:abstractNumId w:val="0"""", """w:abstractNumId w:val="1"""")
            .replace("decimal", "ideographDigital")

        fun read(id: Int): String {
            val body = ConversionXml(context).read("""<w:body xmlns:w="$word"><w:p><w:pPr><w:numPr>
                <w:numId w:val="$id"/></w:numPr></w:pPr></w:p></w:body>""".toByteArray())
            val numbered = NativeDocxNumbering(normalize(source + extra), body) { emptyList() }
            return requireNotNull(numbered.entry(body.elements().single())).value.text
        }

        assertEquals("1.", read(7))
        val error = assertThrows(IllegalArgumentException::class.java) { read(8) }
        assertEquals("Unsupported numbering format", error.message)
    }

    @Test
    fun `cleanup bookkeeping never prunes actual numbering definitions or changes counters`() {
        for (value in listOf("0", "4", "2147483647", "+42")) {
            val root = normalize("<w:abstractNum w:abstractNumId=\"4\"/><w:numIdMacAtCleanup w:val=\"$value\"/>")
            assertEquals(listOf("abstractNum"), root.elements().map { it.name.localPart })
        }
        for (bad in listOf("<w:numIdMacAtCleanup/>", "<w:numIdMacAtCleanup val=\"4\"/>",
            "<w:numIdMacAtCleanup w:val=\"-1\"/>", "<w:numIdMacAtCleanup w:val=\"2147483648\"/>",
            "<w:numIdMacAtCleanup w:val=\"4\">text</w:numIdMacAtCleanup>",
            "<w:numIdMacAtCleanup w:val=\"4\"><w:num/></w:numIdMacAtCleanup>",
            "<w:numIdMacAtCleanup w:val=\"4\"/><w:numIdMacAtCleanup w:val=\"4\"/>")) {
            assertThrows(NativeDocxReadException::class.java, { normalize(bad) }, bad)
        }
    }

    @Test fun `malformed gallery identifiers and invalid section restart declarations remain explicit errors`() {
        for (content in listOf("<w:lvl w:tplc=\"bad\"/>", "<w:lvl w:tentative=\"invalid\"/>",
            "<w:num w16cid:durableId=\"0\"/>", "<w:num w16cid:durableId=\"2147483647\"/>", "<w:num w16cid:durableId=\"ABCDEF01\"/>",
            "<w:abstractNum w15:restartNumberingAfterBreak=\"1\"/>")) {
            val error = assertThrows(NativeDocxReadException::class.java) { normalize(content) }
            assertEquals("word/numbering.xml", error.part)
        }
    }

    @Test fun `foreign attributes or misplaced authoring attributes are preserved for strict downstream rejection`() {
        val root = normalize("""<w:num w:tplc="04090001"/><foreign xmlns="urn:unknown" w:tentative="1"/>""")
        assertTrue(root.elements().all { it.attributes.isNotEmpty() })
    }


    @Test
    fun `numbering style proxy stays available and malformed raw proxy markup is rejected`() {
        val reference = """<w:numStyleLink w:val="NumberingStyle"/>"""
        fun abstract(content: String) = """<w:abstractNum w:abstractNumId="8">$content</w:abstractNum>"""
        val retained = normalize(abstract(reference)).elements().single().elements().single()
        assertEquals("numStyleLink", retained.name.localPart)
        assertEquals("NumberingStyle", retained.attribute(word, "val"))

        for (bad in listOf(reference + reference, reference.replace("/>", """>template</w:numStyleLink>"""),
            reference.replace("""w:val="NumberingStyle"""", """w:val=" """"),
            reference.replace("/>", """ extra="1"/>"""))) {
            assertThrows(NativeDocxReadException::class.java) { normalize(abstract(bad)) }
        }
    }

}
